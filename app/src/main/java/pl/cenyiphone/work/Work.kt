package pl.cenyiphone.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import android.content.pm.ServiceInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.NetworkType
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import pl.cenyiphone.R
import pl.cenyiphone.core.AlertReason
import pl.cenyiphone.core.Format
import pl.cenyiphone.core.FxRate
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.PriceAlert
import pl.cenyiphone.core.ProductSpec
import pl.cenyiphone.core.Products
import pl.cenyiphone.data.SyncRepository
import pl.cenyiphone.ui.MainActivity
import java.util.concurrent.TimeUnit

/** Worker aktualizacji cen – uruchamiany okresowo i ręcznie (widżet / aplikacja). */
class PriceSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val manual = inputData.getBoolean(KEY_MANUAL, false)
        // Ręczne odświeżenie trwa do ~2 min (strony sklepów). Jako usługa pierwszoplanowa ma internet także wtedy, gdy
        // użytkownik wyjdzie z aplikacji, a system ogranicza sieć w tle. Gdy system nie pozwoli jej uruchomić – działamy dalej bez niej.
        if (manual) {
            try {
                setForeground(Notifications.syncForegroundInfo(applicationContext))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // np. ForegroundServiceStartNotAllowedException (start z tła) – zostaje zwykła praca w tle
            }
        }
        return outcome(SyncRepository.sync(applicationContext, manual))
    }

    private fun outcome(result: SyncRepository.Outcome): Result = when (result) {
        SyncRepository.Outcome.SUCCESS,
        SyncRepository.Outcome.NOT_CONFIGURED,
        SyncRepository.Outcome.FAILED -> Result.success() // błąd jest zapisany w stanie i widoczny w aplikacji
        SyncRepository.Outcome.FAILED_TRANSIENT ->
            if (!inputData.getBoolean(KEY_MANUAL, false) && runAttemptCount < 2) Result.retry() else Result.success()
        SyncRepository.Outcome.OFFLINE -> {
            // Bez internetu nie ma czego ponawiać co kilka minut – jedna próba zaraz po powrocie sieci.
            SyncScheduler.runWhenOnline(applicationContext)
            Result.success()
        }
    }

    companion object {
        const val KEY_MANUAL = "manual"
    }

    /** Wymagane dla pracy „expedited" na Androidzie 10–11 (na 12+ nie jest wywoływane). */
    override suspend fun getForegroundInfo(): ForegroundInfo = Notifications.syncForegroundInfo(applicationContext)
}

object SyncScheduler {
    private const val PERIODIC = "price-sync-periodic"
    private const val NOW = "price-sync-now"
    private const val ONLINE = "price-sync-online"

    /** Ceny są sprawdzane co 6 h (≥ raz dziennie nawet przy oszczędzaniu baterii). Serwer odświeża feed 2× dziennie. */
    const val INTERVAL_HOURS = 6L

    fun schedulePeriodic(context: Context) {
        // Tylko z internetem: system daje wtedy aplikacji sieć także w tle (oszczędzanie baterii, Doze).
        val request = PeriodicWorkRequestBuilder<PriceSyncWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Natychmiastowe odświeżenie. Celowo bez ograniczenia sieci – brak internetu ma zostać od razu zgłoszony.
     * Trwające odświeżenie zostaje (drugie stuknięcie go nie przerywa), ale zlecenie, które tylko czeka
     * (np. odroczone przez system albo po wcześniejszym błędzie), jest zastępowane nowym – rusza od razu.
     */
    suspend fun runNow(context: Context) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val running = runCatching { wm.getWorkInfosForUniqueWorkFlow(NOW).first() }
            .getOrDefault(emptyList())
            .any { it.state == WorkInfo.State.RUNNING }
        val request = OneTimeWorkRequestBuilder<PriceSyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(PriceSyncWorker.KEY_MANUAL to true))
            .build()
        wm.enqueueUniqueWork(NOW, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
    }

    /** Jedna próba, gdy telefon znów będzie miał internet (po odświeżeniu bez sieci). */
    fun runWhenOnline(context: Context) {
        val request = OneTimeWorkRequestBuilder<PriceSyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInitialDelay(1, TimeUnit.MINUTES)
            .setInputData(workDataOf(PriceSyncWorker.KEY_MANUAL to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(ONLINE, ExistingWorkPolicy.KEEP, request)
    }
}

object Notifications {
    private const val CHANNEL_SYNC = "sync"
    private const val CHANNEL_DEALS = "deals"
    private const val ID_SYNC = 4201
    private const val ID_DEAL_BASE = 5100
    private const val ID_TEST = 5199

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_SYNC) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN).apply {
                    description = context.getString(R.string.channel_sync_description)
                    setShowBadge(false)
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_DEALS) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_DEALS, context.getString(R.string.channel_deals), NotificationManager.IMPORTANCE_HIGH).apply {
                    description = context.getString(R.string.channel_deals_description)
                }
            )
        }
    }

    /** Czy system pozwala pokazać powiadomienie (Android 13+: zgoda POST_NOTIFICATIONS). */
    fun canNotify(context: Context): Boolean {
        val permitted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return permitted && NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun showPriceAlert(context: Context, spec: ProductSpec, alert: PriceAlert, fx: FxRate?) {
        val best = alert.best
        val o = best.offer
        val m = o.market
        val head = "${spec.label} · ${m.flag} ${m.shortLabel}"
        val title = when (alert.reason) {
            AlertReason.DROP -> "$head: cena spadła o ${Format.plnWhole((alert.previousPln ?: best.pricePln) - best.pricePln)} – ${Format.plnWhole(best.pricePln)}"
            AlertReason.DEAL, AlertReason.LEVEL_UP -> "$head: ${best.level.labelPl} – ${Format.plnWhole(best.pricePln)}"
        }
        val text = listOfNotNull(
            o.shop,
            o.color,
            Format.money(o.price + o.shipping, o.currency) + if (m == Market.UK && fx != null) " (kurs ${Format.rate(fx.gbpPln)})" else "",
        ).joinToString(" · ")
        val big = text + (alert.previousPln?.let { "\nWcześniej najniżej: ${Format.plnWhole(it)}" } ?: "")
        val index = Products.ALL.indexOf(spec).coerceAtLeast(0)
        post(context, ID_DEAL_BASE + index * 10 + m.ordinal, title, text, big, o.url)
    }

    fun showTest(context: Context) {
        ensureChannel(context)
        post(
            context, ID_TEST,
            "Test: 256 GB · 🇵🇱 PL: dobra oferta – 6 499 zł",
            "Tak będzie wyglądać powiadomienie o promocji.",
            "Tak będzie wyglądać powiadomienie o promocji. To tylko test – cena jest przykładowa.",
            null,
        )
    }

    @SuppressLint("MissingPermission") // sprawdzane w canNotify()
    private fun post(context: Context, id: Int, title: String, text: String, bigText: String, url: String?) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val open = PendingIntent.getActivity(
            context, id,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_DEALS)
            .setSmallIcon(R.drawable.ic_stat_deal)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setContentIntent(open)
            .setAutoCancel(true)
        if (url != null) {
            val shop = PendingIntent.getActivity(
                context, id + 1000,
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, "Otwórz ofertę", shop)
        }
        try {
            NotificationManagerCompat.from(context).notify(id, builder.build())
        } catch (e: SecurityException) {
            // zgoda cofnięta w międzyczasie – pomijamy
        }
    }

    fun syncForegroundInfo(context: Context): ForegroundInfo {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_SYNC)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(context.getString(R.string.notification_sync_title))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .setSilent(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(ID_SYNC, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(ID_SYNC, notification)
        }
    }
}
