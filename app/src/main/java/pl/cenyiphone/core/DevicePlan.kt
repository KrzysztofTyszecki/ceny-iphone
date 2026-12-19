package pl.cenyiphone.core

/**
 * Które sklepy telefon ma czytać w tym przebiegu – decyzja osobno dla każdego sklepu:
 *  • sklep, który serwer odczytał (status inny niż „błąd") – nie,
 *  • sklep z udanym odczytem z telefonu młodszym niż odstęp (30 min ręcznie / 11 h automatycznie) – nie,
 *  • sklep bez udanego odczytu z telefonu (błąd, „nie sprawdzono", nigdy) – tak, przy każdym odświeżeniu.
 * Dzięki temu ponowienie po naprawie sieci nie czeka na odstęp liczony od poprzedniej, nieudanej próby.
 */
object DevicePlan {

    fun shopsToRead(
        config: DeviceConfig,
        serverStatuses: List<SourceStatus>,
        previous: List<SourceStatus>,
        now: Long,
        manual: Boolean,
    ): List<DeviceShop> {
        val minAge = if (manual) Rules.DEVICE_MANUAL_INTERVAL_MINUTES * 60_000L else Rules.DEVICE_AUTO_INTERVAL_HOURS * Rules.HOUR_MS
        return config.shops.filter { shop ->
            val server = serverStatuses.firstOrNull { it.shopKey == shop.shopKey && it.method != DEVICE_METHOD }?.state
                ?: shop.serverStatus
            if (server != null && server != SourceState.ERROR) return@filter false
            val phone = previous.firstOrNull { it.shopKey == shop.shopKey && it.method == DEVICE_METHOD }
            val freshOk = phone != null && phone.state != SourceState.ERROR && phone.checkedAt != null &&
                now - phone.checkedAt in 0 until minAge
            !freshOk
        }
    }
}
