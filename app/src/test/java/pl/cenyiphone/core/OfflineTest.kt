package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.cenyiphone.core.TestData.FX
import pl.cenyiphone.core.TestData.H
import pl.cenyiphone.core.TestData.NOW
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** Brak internetu w telefonie to nie błąd sklepu: status i ceny z ostatniego udanego odczytu zostają. */
class OfflineTest {

    @Test fun classifiesNetworkErrors() {
        assertTrue(Offline.isOffline(UnknownHostException("www.currys.co.uk")))
        assertTrue(Offline.isOffline(ConnectException("failed to connect")))
        assertTrue(Offline.isOffline(SocketException("Network is unreachable")))
        assertFalse(Offline.isOffline(SocketException("Connection reset")))      // zerwanie przez sklep
        assertFalse(Offline.isOffline(SocketTimeoutException("timeout")))        // wolny sklep (np. John Lewis)
        assertFalse(Offline.isOffline(null))
    }

    private val serverFeed = TestData.feed(
        offers = listOf(TestData.offer(market = Market.PL, shop = "MediaMarkt", price = 6799.0)),
        sources = listOf(
            TestData.source(Market.PL, "MediaMarkt", SourceState.OK),
            TestData.source(Market.UK, "Currys", SourceState.ERROR).copy(message = "HTTP 403"),
            TestData.source(Market.PL, "x-kom", SourceState.ERROR).copy(message = "HTTP 403"),
        ),
    )

    private fun firstRead(): AppState {
        val batch = DeviceBatch(
            offers = listOf(
                TestData.offer(market = Market.UK, shop = "Currys", price = 1249.0).copy(source = DEVICE_METHOD),
                TestData.offer(market = Market.PL, shop = "x-kom", price = 6599.0).copy(source = DEVICE_METHOD),
            ),
            sources = listOf(
                SourceStatus("Currys", Market.UK, SourceState.OK, DEVICE_METHOD, null, NOW, 1),
                SourceStatus("x-kom", Market.PL, SourceState.OK, DEVICE_METHOD, null, NOW, 1),
            ),
            ranAt = NOW,
        )
        return PriceLogic.applySync(AppState(), serverFeed, null, FX, null, NOW, batch)
    }

    @Test fun offlineShopsKeepLastSuccessfulPhoneRead() {
        val s1 = firstRead()
        val later = NOW + 9 * H
        val offline = DeviceBatch(
            offers = emptyList(),
            sources = emptyList(),
            ranAt = later,
            notChecked = listOf(Market.UK to "Currys", Market.PL to "x-kom").associate { (m, name) ->
                TestData.source(m, name, SourceState.ERROR).shopKey to "brak połączenia z internetem"
            },
        )
        val s2 = PriceLogic.applySync(s1, serverFeed.copy(generatedAt = later - H), null, FX, null, later, offline)

        for (shop in listOf("Currys", "x-kom")) {
            val st = s2.sources.single { it.shop == shop }
            assertEquals(shop, SourceState.OK, st.state)                 // ✓ z ostatniego odczytu, nie „błąd"
            assertEquals(shop, NOW, st.checkedAt)                        // z uczciwą datą tamtego odczytu
        }
        assertTrue(s2.primary.warnings.none { it.contains("Currys") || it.contains("x-kom") })
        assertEquals(6599.0, PriceLogic.best(Market.PL, s2.offers, s2.fx, later)!!.pricePln, 0.001)
        assertEquals(NOW, s2.deviceLastRun)                              // termin kolejnego odczytu się nie przesuwa
    }

    @Test fun offlineWithoutEarlierReadSaysNotChecked() {
        val offline = DeviceBatch(
            offers = emptyList(), sources = emptyList(), ranAt = NOW,
            notChecked = mapOf(TestData.source(Market.UK, "Currys", SourceState.ERROR).shopKey to "brak połączenia z internetem"),
        )
        val s = PriceLogic.applySync(AppState(), serverFeed, null, FX, null, NOW, offline)
        val st = s.sources.single { it.shop == "Currys" }
        assertEquals(SourceState.ERROR, st.state)                        // bez żadnej ceny nadal brak danych sklepu
        assertTrue(st.message!!.contains("telefon: nie sprawdzono – brak połączenia z internetem"))
        assertEquals(null, s.deviceLastRun)
    }

    @Test fun oldPhoneReadExpiresAfter72h() {
        val s1 = firstRead()
        val later = NOW + 73 * H
        val s2 = PriceLogic.applySync(s1, serverFeed.copy(generatedAt = later - H), null, FX, null, later, null)
        assertEquals(SourceState.ERROR, s2.sources.single { it.shop == "Currys" }.state)
        assertNotNull(s2.sources.single { it.shop == "Currys" }.message)
    }
}
