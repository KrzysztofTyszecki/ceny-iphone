package pl.cenyiphone.data

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.cenyiphone.core.Alerts
import pl.cenyiphone.core.AppState
import pl.cenyiphone.core.DEVICE_METHOD
import pl.cenyiphone.core.DeviceBatch
import pl.cenyiphone.core.DeviceConfig
import pl.cenyiphone.core.DevicePlan
import pl.cenyiphone.core.FeedFormatException
import pl.cenyiphone.core.FxFormatException
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.Offline
import pl.cenyiphone.core.ParsedFeed
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.core.Products
import pl.cenyiphone.core.Rules
import pl.cenyiphone.core.SourceState
import pl.cenyiphone.widget.WidgetUpdater
import pl.cenyiphone.work.Notifications
import pl.cenyiphone.work.SyncScheduler
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/** Jeden przebieg aktualizacji: feed + kurs → walidacja i scalenie → zapis → odświeżenie widżetów. */
object SyncRepository {

    /** OFFLINE = telefon nie miał internetu – nic nie sprawdzono, ostatnie ceny zostają, ponowimy po powrocie sieci. */
    enum class Outcome { SUCCESS, FAILED_TRANSIENT, FAILED, NOT_CONFIGURED, OFFLINE }

    private val mutex = Mutex()

    /** @param manual odświeżenie zlecone przez użytkownika (widżet / aplikacja) – krótszy limit odczytu stron przez telefon. */
    /** Stuknięcie „odśwież": od razu kręcące się kółko w aplikacji i niebieska kropka w widżecie, zanim system uruchomi pracę. */
    suspend fun markRefreshRequested(context: Context) {
        val app = context.applicationContext
        StateStore(app).update { it.copy(refreshingSince = System.currentTimeMillis()) }
        WidgetUpdater.updateAll(app)
    }

    suspend fun sync(context: Context, manual: Boolean = false): Outcome = mutex.withLock {
        val app = context.applicationContext
        val store = StateStore(app)
        val startedAt = System.currentTimeMillis()
        store.update { it.copy(refreshingSince = startedAt) }
        WidgetUpdater.updateAll(app)
        try {
            val url = store.feedUrlNow()
            if (url.isBlank()) {
                store.update {
                    it.copy(
                        refreshingSince = null,
                        lastAttemptAt = startedAt,
                        lastError = "nie ustawiono adresu feedu z cenami – otwórz aplikację → ⚙ Ustawienia",
                    )
                }
                return@withLock Outcome.NOT_CONFIGURED
            }

            // Feedy wszystkich wariantów (256 GB = widżet, 512 GB = tylko aplikacja) i kurs – równolegle.
            val (feeds, fx) = coroutineScope {
                val feeds = Products.ALL.associate { spec ->
                    spec.id to async { attempt { FeedClient.fetch(Products.feedUrl(spec, url)) } }
                }
                val fx = async { attempt { FxClient.fetch(startedAt) } }
                feeds.mapValues { it.value.await() } to fx.await()
            }

            // Ani feed, ani kurs nie przyszły z powodu braku sieci → telefon jest offline: nie czytamy stron sklepów
            // (to dałoby same „błędy"), a komunikat mówi wprost, że chodzi o internet w telefonie.
            val offline = Offline.isOffline(feeds[Products.PRIMARY.id]?.exceptionOrNull()) && Offline.isOffline(fx.exceptionOrNull())
            val offlineReason = if (offline) (NetworkStatus.problem(app) ?: "brak połączenia z internetem") +
                " – ostatnie ceny zostają, sprawdzę ponownie, gdy wróci internet" else null
            fun problem(e: Throwable?): String? = e?.let { if (offline && Offline.isOffline(it)) offlineReason else describe(it) }

            // Sklepy, których serwer nie mógł odczytać (blokada), telefon próbuje odczytać sam.
            val devices = if (!offline && store.deviceFetchNow()) runDevice(app, store.read(), feeds, manual) else emptyMap()

            val now = System.currentTimeMillis()
            val next = store.update { prev ->
                PriceLogic.applySync(
                    prev = prev,
                    feeds = feeds.mapValues { (_, r) -> PriceLogic.FeedResult(r.getOrNull(), problem(r.exceptionOrNull())) },
                    fx = fx.getOrNull(),
                    fxError = problem(fx.exceptionOrNull()),
                    now = now,
                    devices = devices,
                )
            }
            notifyDeals(app, store, next, now)
            // Część sklepów nie została sprawdzona, bo w trakcie zniknął internet – jedna dodatkowa próba po jego powrocie.
            if (devices.values.any { it.notChecked.isNotEmpty() }) SyncScheduler.runWhenOnline(app)
            val primaryFeedError = feeds[Products.PRIMARY.id]?.exceptionOrNull()
            when {
                next.lastError == null -> Outcome.SUCCESS
                offline -> Outcome.OFFLINE
                primaryFeedError is IOException || fx.exceptionOrNull() is IOException -> Outcome.FAILED_TRANSIENT
                else -> Outcome.FAILED
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) { store.update { it.copy(refreshingSince = null) } }
            throw e
        } catch (e: Exception) {
            // Nieoczekiwany błąd – nigdy nie zostawiamy „wiszącego" odświeżania ani nie kasujemy ostatnich cen.
            store.update { it.copy(refreshingSince = null, lastAttemptAt = startedAt, lastError = describe(e)) }
            Outcome.FAILED
        } finally {
            withContext(NonCancellable) { WidgetUpdater.updateAll(app) }
        }
    }

    /** Promocje: porównanie z punktem odniesienia, zapis nowego punktu, powiadomienie (jeśli włączone) – dla każdego wariantu. */
    private suspend fun notifyDeals(context: Context, store: StateStore, state: AppState, now: Long) {
        val notify = store.notificationsNow()
        for (spec in Products.ALL) {
            val data = state.product(spec.id)
            val bests = Market.entries.associateWith { spec.best(it, data.offers, state.fx, now) }
            val (alerts, baselines) = Alerts.evaluate(data.alertBaselines, bests, now)
            if (baselines != data.alertBaselines) {
                store.update { it.withProduct(spec.id, it.product(spec.id).copy(alertBaselines = baselines)) }
            }
            if (alerts.isNotEmpty() && notify) alerts.forEach { Notifications.showPriceAlert(context, spec, it, state.fx) }
        }
    }

    private suspend fun runDevice(context: Context, prev: AppState, feeds: Map<String, Result<ParsedFeed>>, manual: Boolean): Map<String, DeviceBatch> {
        val now = System.currentTimeMillis()
        val deadline = now + if (manual) DEVICE_BUDGET_MANUAL_MS else DEVICE_BUDGET_AUTO_MS
        val jobs = Products.ALL.mapNotNull { spec -> // najpierw 256 GB (widżet)
            val data = prev.product(spec.id)
            val feed = feeds[spec.id]?.getOrNull()?.takeIf { it.product == spec.id }
            val config = DeviceConfig.parse(feed?.deviceJson ?: data.deviceConfigJson) ?: return@mapNotNull null
            if (config.product.storageGb != spec.storageGb) return@mapNotNull null
            val shops = DevicePlan.shopsToRead(config, feed?.sources ?: data.sources, data.sources, now, manual)
            if (shops.isEmpty()) null else DeviceJob(spec.id, config.product, shops)
        }
        if (jobs.isEmpty()) return emptyMap()
        // Jeden „odczytywacz" na cały przebieg: wspólne robots.txt, tempo i pamięć odmów dla obu wariantów.
        return DeviceFetcher(networkProblem = { NetworkStatus.problem(context) }).runAll(jobs, deadline)
    }

    /** Odczyt stron przez telefon nie może przeciągać odświeżania (praca „expedited" ma ograniczony czas). */
    private const val DEVICE_BUDGET_MANUAL_MS = 240_000L
    private const val DEVICE_BUDGET_AUTO_MS = 300_000L

    fun describe(e: Throwable): String = when (e) {
        is HttpException -> when (e.code) {
            404 -> "serwer: nie znaleziono feedu (HTTP 404) – sprawdź adres"
            in 500..599 -> "serwer chwilowo niedostępny (HTTP ${e.code})"
            else -> "serwer odpowiedział HTTP ${e.code}"
        }
        is UnknownHostException -> "brak połączenia z internetem w telefonie"
        is SocketTimeoutException -> "przekroczono czas oczekiwania na odpowiedź"
        is InterruptedIOException -> "pobieranie trwało zbyt długo (wolny internet?)"
        is FeedFormatException -> "błędny format danych: ${e.message}"
        is FxFormatException -> e.message ?: "błędny format kursu"
        is IOException -> e.message ?: "błąd sieci"
        else -> e.message ?: e.javaClass.simpleName
    }
}
