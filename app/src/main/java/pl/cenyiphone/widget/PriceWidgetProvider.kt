package pl.cenyiphone.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import pl.cenyiphone.core.AppState
import pl.cenyiphone.data.StateStore
import pl.cenyiphone.data.SyncRepository
import pl.cenyiphone.work.SyncScheduler

/**
 * Widżet 2 × 1 oparty na AppWidgetProvider + RemoteViews (uzasadnienie wyboru w README).
 * Dotknięcie cen → aplikacja; dotknięcie kropki po prawej → ręczne odświeżenie.
 */
class PriceWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        async(context) { WidgetUpdater.update(context, appWidgetIds) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        // zmiana rozmiaru → przeliczenie wielkości tekstu
        async(context) { WidgetUpdater.update(context, intArrayOf(appWidgetId)) }
    }

    override fun onEnabled(context: Context) {
        // pierwszy widżet na ekranie: upewnij się, że harmonogram działa i pobierz dane od razu
        SyncScheduler.schedulePeriodic(context)
        async(context) { SyncScheduler.runNow(context) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            async(context) {
                // natychmiastowa informacja zwrotna (niebieska kropka, także w aplikacji), potem właściwe odświeżenie
                SyncRepository.markRefreshRequested(context)
                SyncScheduler.runNow(context)
            }
        }
    }

    /** Krótka praca w tle z goAsync() – odczyt DataStore nie blokuje wątku głównego. */
    private fun async(context: Context, block: suspend () -> Unit) {
        val pending = goAsync()
        scope.launch {
            try {
                block()
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "pl.cenyiphone.action.REFRESH_PRICES"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}

object WidgetUpdater {

    suspend fun updateAll(context: Context, showRefreshing: Boolean = false) {
        val app = context.applicationContext
        val ids = AppWidgetManager.getInstance(app)
            .getAppWidgetIds(ComponentName(app, PriceWidgetProvider::class.java))
        if (ids.isNotEmpty()) update(app, ids, showRefreshing)
    }

    suspend fun update(context: Context, ids: IntArray, showRefreshing: Boolean = false) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        val now = System.currentTimeMillis()
        val stored: AppState = StateStore(app).read()
        val state = if (showRefreshing) stored.copy(refreshingSince = now) else stored
        for (id in ids) {
            manager.updateAppWidget(id, WidgetRenderer.build(app, manager, id, state, now))
        }
    }
}
