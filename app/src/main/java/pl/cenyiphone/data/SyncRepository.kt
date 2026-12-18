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
import pl.cenyiphone.core.FeedFormatException
import pl.cenyiphone.core.FxFormatException
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.ParsedFeed
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.core.Rules
import pl.cenyiphone.core.SourceState
import pl.cenyiphone.widget.WidgetUpdater
import pl.cenyiphone.work.Notifications
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/** Jeden przebieg aktualizacji: feed + kurs → walidacja i scalenie → zapis → odświeżenie widżetów. */
object SyncRepository {

    enum class Outcome { SUCCESS, FAILED_TRANSIENT, FAILED, NOT_CONFIGURED }

    private val mutex = Mutex()

    /** @param manual odświeżenie zlecone przez użytkownika (widżet / aplikacja) – krótszy limit odczytu stron przez telefon. */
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

            val (feed, fx) = coroutineScope {
                val feed = async { attempt { FeedClient.fetch(url) } }
                val fx = async { attempt { FxClient.fetch(startedAt) } }
                feed.await() to fx.await()
            }

            // Sklepy, których serwer nie mógł odczytać (blokada), telefon próbuje odczytać sam.
            val device = if (store.deviceFetchNow()) runDevice(store.read(), feed.getOrNull(), manual) else null

            val now = System.currentTimeMillis()
            val next = store.update { prev ->
                PriceLogic.applySync(
                    prev = prev,
                    feed = feed.getOrNull(),
                    feedError = feed.exceptionOrNull()?.let(::describe),
                    fx = fx.getOrNull(),
                    fxError = fx.exceptionOrNull()?.let(::describe),
                    now = now,
                    device = device,
                )
            }
            notifyDeals(app, store, next, now)
            when {
                next.lastError == null -> Outcome.SUCCESS
                feed.exceptionOrNull() is IOException || fx.exceptionOrNull() is IOException -> Outcome.FAILED_TRANSIENT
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

    /** Promocje: porównanie z punktem odniesienia, zapis nowego punktu, powiadomienie (jeśli włączone). */
    private suspend fun notifyDeals(context: Context, store: StateStore, state: AppState, now: Long) {
        val bests = Market.entries.associateWith { PriceLogic.best(it, state.offers, state.fx, now) }
        val (alerts, baselines) = Alerts.evaluate(state.alertBaselines, bests, now)
        if (baselines != state.alertBaselines) store.update { it.copy(alertBaselines = baselines) }
        if (alerts.isNotEmpty() && store.notificationsNow()) {
            alerts.forEach { Notifications.showPriceAlert(context, it, state.fx) }
        }
    }

    private suspend fun runDevice(prev: AppState, feed: ParsedFeed?, manual: Boolean): DeviceBatch? {
        val config = DeviceConfig.parse(feed?.deviceJson ?: prev.deviceConfigJson) ?: return null
        val now = System.currentTimeMillis()
        val minInterval = if (manual) Rules.DEVICE_MANUAL_INTERVAL_MINUTES * 60_000L else Rules.DEVICE_AUTO_INTERVAL_HOURS * Rules.HOUR_MS
        val last = prev.deviceLastRun
        if (last != null && now - last in 0 until minInterval) return null
        val statuses = feed?.sources ?: prev.sources
        val shops = config.shops.filter { shop ->
            val server = statuses.firstOrNull { it.shopKey == shop.shopKey && it.method != DEVICE_METHOD }?.state ?: shop.serverStatus
            server == null || server == SourceState.ERROR
        }
        if (shops.isEmpty()) return null
        return DeviceFetcher.run(config.product, shops, deadline = now + DEVICE_BUDGET_MS)
    }

    /** Odczyt stron przez telefon nie może przeciągać odświeżania (praca „expedited" ma ograniczony czas). */
    private const val DEVICE_BUDGET_MS = 100_000L

    fun describe(e: Throwable): String = when (e) {
        is HttpException -> when (e.code) {
            404 -> "serwer: nie znaleziono feedu (HTTP 404) – sprawdź adres"
            in 500..599 -> "serwer chwilowo niedostępny (HTTP ${e.code})"
            else -> "serwer odpowiedział HTTP ${e.code}"
        }
        is UnknownHostException -> "brak połączenia z internetem"
        is SocketTimeoutException -> "przekroczono czas oczekiwania na odpowiedź"
        is FeedFormatException -> "błędny format danych: ${e.message}"
        is FxFormatException -> e.message ?: "błędny format kursu"
        is IOException -> e.message ?: "błąd sieci"
        else -> e.message ?: e.javaClass.simpleName
    }
}
