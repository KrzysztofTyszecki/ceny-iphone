package pl.cenyiphone.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo

/** Czy aplikacja ma teraz dostęp do internetu – i jeśli nie, dlaczego (do komunikatów). */
object NetworkStatus {

    /** null = jest sieć z internetem; inaczej powód po polsku. */
    fun problem(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return try {
            @Suppress("DEPRECATION")
            val blocked = cm.activeNetworkInfo?.detailedState == NetworkInfo.DetailedState.BLOCKED
            if (blocked) return "system zablokował aplikacji internet w tle (oszczędzanie baterii lub danych)"
            val network = cm.activeNetwork ?: return "brak połączenia z internetem"
            val caps = cm.getNetworkCapabilities(network) ?: return "brak połączenia z internetem"
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) "brak połączenia z internetem" else null
        } catch (e: SecurityException) {
            null // bez uprawnienia nie rozstrzygamy – o braku sieci powiedzą same zapytania
        }
    }
}
