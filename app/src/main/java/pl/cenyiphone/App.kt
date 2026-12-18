package pl.cenyiphone

import android.app.Application
import pl.cenyiphone.work.Notifications
import pl.cenyiphone.work.SyncScheduler

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
        // Idempotentne: unikalna praca okresowa (co 6 h) – przetrwa restart telefonu.
        SyncScheduler.schedulePeriodic(this)
    }
}
