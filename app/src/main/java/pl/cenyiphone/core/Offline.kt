package pl.cenyiphone.core

import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException

/** Błędy, które oznaczają brak internetu po stronie telefonu, a nie problem sklepu. */
object Offline {
    fun isOffline(e: Throwable?): Boolean = when (e) {
        null -> false
        is UnknownHostException, is ConnectException, is NoRouteToHostException -> true
        is SocketException -> e.message.orEmpty().contains("unreachable", ignoreCase = true)
        else -> false
    }
}
