package pl.cenyiphone.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.lifecycleScope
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
import pl.cenyiphone.data.SyncRepository
import pl.cenyiphone.work.Notifications
import pl.cenyiphone.work.SyncScheduler

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // Android 13+: przy pierwszym uruchomieniu jednorazowo pytamy o zgodę na powiadomienia o promocjach.
        lifecycleScope.launch {
            if (vm.shouldAskForNotificationPermission()) requestNotificationPermission()
        }
        setContent {
            AppTheme {
                val model by vm.ui.collectAsStateWithLifecycle()
                MainScreen(
                    model = model,
                    onRefresh = vm::refresh,
                    onSaveSettings = { url, device, notify ->
                        vm.saveSettings(url, device, notify)
                        if (notify && !notificationsPermitted(this)) requestNotificationPermission()
                    },
                    onTestNotification = vm::testNotification,
                )
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

/** Android 13+: czy jest zgoda na powiadomienia (niżej – zawsze tak). */
fun notificationsPermitted(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

data class UiModel(
    val state: AppState,
    val feedUrl: String,
    val deviceFetch: Boolean,
    val notifications: Boolean,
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

    val ui: StateFlow<UiModel> = combine(store.state, store.feedUrl, store.deviceFetch, store.notifications, ticker) { state, url, device, notify, _ ->
        // Zegar odczytany przy KAŻDEJ zmianie (nie z ostatniego „tyknięcia" sprzed nawet 30 s) – inaczej świeżo
        // ustawiona flaga odświeżania wyglądała na „z przyszłości" i kółko pokazywało się dopiero po chwili.
        UiModel(state, url, device, notify, System.currentTimeMillis())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UiModel(AppState(), "", true, true, System.currentTimeMillis(), loading = true))

    init {
        // Otwarcie aplikacji odświeża dane, jeśli ostatnia próba była ponad godzinę temu.
        viewModelScope.launch {
            val s = store.read()
            val last = s.lastAttemptAt
            if (last == null || System.currentTimeMillis() - last > 60 * 60 * 1000L) SyncScheduler.runNow(getApplication<Application>())
        }
    }

    fun refresh() {
        val app = getApplication<Application>()
        viewModelScope.launch {
            SyncRepository.markRefreshRequested(app)
            SyncScheduler.runNow(app)
        }
    }

    fun saveSettings(url: String, deviceFetch: Boolean, notifications: Boolean) {
        viewModelScope.launch {
            store.setFeedUrl(url)
            store.setDeviceFetch(deviceFetch)
            store.setNotifications(notifications)
            SyncScheduler.runNow(getApplication<Application>())
        }
    }

    fun testNotification() = Notifications.showTest(getApplication<Application>())

    suspend fun shouldAskForNotificationPermission(): Boolean {
        val app = getApplication<Application>()
        if (notificationsPermitted(app) || !store.notificationsNow()) return false
        return store.firstNotificationPermissionAsk()
    }
}
