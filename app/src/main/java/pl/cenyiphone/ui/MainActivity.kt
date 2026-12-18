package pl.cenyiphone.ui

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import pl.cenyiphone.core.AppState
import pl.cenyiphone.data.StateStore
import pl.cenyiphone.work.SyncScheduler

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            AppTheme {
                val model by vm.ui.collectAsStateWithLifecycle()
                MainScreen(
                    model = model,
                    onRefresh = vm::refresh,
                    onSaveSettings = vm::saveSettings,
                )
            }
        }
    }
}

data class UiModel(
    val state: AppState,
    val feedUrl: String,
    val deviceFetch: Boolean,
    val now: Long,
    val loading: Boolean = false,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val store = StateStore(app)

    /** Co 30 s przelicza „x min temu" i wygasanie cen, także gdy dane się nie zmieniają. */
    private val ticker = flow {
        while (true) {
            emit(System.currentTimeMillis())
            delay(30_000)
        }
    }

    val ui: StateFlow<UiModel> = combine(store.state, store.feedUrl, store.deviceFetch, ticker) { state, url, device, now ->
        UiModel(state, url, device, now)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiModel(AppState(), "", true, System.currentTimeMillis(), loading = true))

    init {
        // Otwarcie aplikacji odświeża dane, jeśli ostatnia próba była ponad godzinę temu.
        viewModelScope.launch {
            val s = store.read()
            val last = s.lastAttemptAt
            if (last == null || System.currentTimeMillis() - last > 60 * 60 * 1000L) SyncScheduler.runNow(getApplication<Application>())
        }
    }

    fun refresh() = SyncScheduler.runNow(getApplication<Application>())

    fun saveSettings(url: String, deviceFetch: Boolean) {
        viewModelScope.launch {
            store.setFeedUrl(url)
            store.setDeviceFetch(deviceFetch)
            SyncScheduler.runNow(getApplication<Application>())
        }
    }
}
