package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.cenyiphone.core.TestData.NOW

/** Kółko „odświeżam" ma się pokazać od razu po stuknięciu, nawet gdy zegar ekranu jest o kilkadziesiąt sekund „spóźniony". */
class IndicatorTest {
    private val base = AppState(lastAttemptAt = NOW - 60_000L, lastSuccessAt = NOW - 60_000L)

    @Test fun refreshFlagSetAfterLastClockTick() {
        // flaga ustawiona 25 s po ostatnim odczycie zegaru przez ekran
        assertEquals(SyncIndicator.REFRESHING, PriceLogic.indicator(base.copy(refreshingSince = NOW + 25_000L), NOW))
    }

    @Test fun longPhoneReadStillShowsRefreshing() {
        assertEquals(SyncIndicator.REFRESHING, PriceLogic.indicator(base.copy(refreshingSince = NOW - 5 * 60_000L), NOW))
    }

    @Test fun staleFlagExpires() {
        assertEquals(SyncIndicator.OK, PriceLogic.indicator(base.copy(refreshingSince = NOW - 7 * 60_000L), NOW))
    }
}
