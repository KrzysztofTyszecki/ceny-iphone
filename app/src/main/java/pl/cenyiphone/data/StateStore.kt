package pl.cenyiphone.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import pl.cenyiphone.BuildConfig
import pl.cenyiphone.core.AppState
import pl.cenyiphone.core.StateCodec
import java.io.IOException

private val Context.priceDataStore: DataStore<Preferences> by preferencesDataStore(name = "price_state")

/**
 * Trwały stan aplikacji (DataStore Preferences): oferty, kurs, historia, statusy aktualizacji
 * oraz adres feedu. Jeden obiekt DataStore na proces – współdzielony przez UI, widżet i Workera.
 */
class StateStore(context: Context) {
    private val ds = context.applicationContext.priceDataStore

    private val prefs: Flow<Preferences> = ds.data.catch { e ->
        if (e is IOException) emit(emptyPreferences()) else throw e
    }

    val state: Flow<AppState> = prefs.map { StateCodec.decode(it[KEY_STATE]) }.distinctUntilChanged()

    val feedUrl: Flow<String> = prefs.map { (it[KEY_FEED_URL] ?: BuildConfig.DEFAULT_FEED_URL).trim() }.distinctUntilChanged()

    /** Czy telefon ma sam odczytywać strony sklepów blokujących serwer (domyślnie tak). */
    val deviceFetch: Flow<Boolean> = prefs.map { it[KEY_DEVICE_FETCH] ?: true }.distinctUntilChanged()

    suspend fun read(): AppState = state.first()

    suspend fun deviceFetchNow(): Boolean = deviceFetch.first()

    /** Powiadomienia o promocjach (domyślnie włączone; na Androidzie 13+ potrzebna jest też zgoda systemu). */
    val notifications: Flow<Boolean> = prefs.map { it[KEY_NOTIFY] ?: true }.distinctUntilChanged()

    suspend fun notificationsNow(): Boolean = notifications.first()

    suspend fun setNotifications(enabled: Boolean) {
        ds.edit { it[KEY_NOTIFY] = enabled }
    }

    /** Zwraca true tylko za pierwszym razem – żeby o zgodę na powiadomienia pytać automatycznie najwyżej raz. */
    suspend fun firstNotificationPermissionAsk(): Boolean {
        var first = false
        ds.edit { p ->
            first = p[KEY_NOTIFY_ASKED] != true
            p[KEY_NOTIFY_ASKED] = true
        }
        return first
    }

    suspend fun setDeviceFetch(enabled: Boolean) {
        ds.edit { it[KEY_DEVICE_FETCH] = enabled }
    }

    suspend fun feedUrlNow(): String = feedUrl.first()

    /** Atomowa modyfikacja stanu (DataStore serializuje zapisy). */
    suspend fun update(transform: (AppState) -> AppState): AppState {
        var result = AppState()
        ds.edit { p ->
            val next = transform(StateCodec.decode(p[KEY_STATE]))
            p[KEY_STATE] = StateCodec.encode(next)
            result = next
        }
        return result
    }

    suspend fun setFeedUrl(url: String) {
        ds.edit { it[KEY_FEED_URL] = url.trim() }
    }

    private companion object {
        val KEY_STATE = stringPreferencesKey("state_json")
        val KEY_FEED_URL = stringPreferencesKey("feed_url")
        val KEY_DEVICE_FETCH = booleanPreferencesKey("device_fetch")
        val KEY_NOTIFY = booleanPreferencesKey("notify_deals")
        val KEY_NOTIFY_ASKED = booleanPreferencesKey("notify_permission_asked")
    }
}
