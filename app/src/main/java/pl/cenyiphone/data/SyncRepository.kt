package pl.cenyiphone.data

import android.content.Context
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import pl.cenyiphone.core.FeedFormatException
import pl.cenyiphone.core.FxFormatException
import pl.cenyiphone.core.PriceLogic
import pl.cenyiphone.widget.WidgetUpdater
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlin.coroutines.cancellation.CancellationException

/** Jeden przebieg aktualizacji: feed + kurs → walidacja i scalenie → zapis → odświeżenie widżetów. */
object SyncRepository {

    enum class Outcome { SUCCESS, FAILED_TRANSIENT, FAILED, NOT_CONFIGURED }

    private val mutex = Mutex()

    suspend fun sync(context: Context): Outcome = mutex.withLock {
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

            val now = System.currentTimeMillis()
            val next = store.update { prev ->
                PriceLogic.applySync(
                    prev = prev,
                    feed = feed.getOrNull(),
                    feedError = feed.exceptionOrNull()?.let(::describe),
                    fx = fx.getOrNull(),
                    fxError = fx.exceptionOrNull()?.let(::describe),
                    now = now,
                )
            }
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
