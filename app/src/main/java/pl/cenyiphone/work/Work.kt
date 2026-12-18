package pl.cenyiphone.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.ListenableWorker.Result
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import pl.cenyiphone.R
import pl.cenyiphone.data.SyncRepository
import java.util.concurrent.TimeUnit

/** Worker aktualizacji cen – uruchamiany okresowo i ręcznie (widżet / aplikacja). */
class PriceSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = when (SyncRepository.sync(applicationContext, inputData.getBoolean(KEY_MANUAL, false))) {
        SyncRepository.Outcome.SUCCESS,
        SyncRepository.Outcome.NOT_CONFIGURED,
        SyncRepository.Outcome.FAILED -> Result.success() // błąd jest zapisany w stanie i widoczny w aplikacji
        SyncRepository.Outcome.FAILED_TRANSIENT -> if (runAttemptCount < 2) Result.retry() else Result.success()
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

    /** Ceny są sprawdzane co 6 h (≥ raz dziennie nawet przy oszczędzaniu baterii). Serwer odświeża feed 2× dziennie. */
    const val INTERVAL_HOURS = 6L

    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<PriceSyncWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /** Natychmiastowe odświeżenie. Celowo bez ograniczenia sieci – brak internetu ma zostać od razu zgłoszony. */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<PriceSyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(workDataOf(PriceSyncWorker.KEY_MANUAL to true))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }
}

object Notifications {
    private const val CHANNEL_SYNC = "sync"
    private const val ID_SYNC = 4201

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_SYNC) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SYNC, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN).apply {
                description = context.getString(R.string.channel_sync_description)
                setShowBadge(false)
            }
        )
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
        return ForegroundInfo(ID_SYNC, notification)
    }
}
