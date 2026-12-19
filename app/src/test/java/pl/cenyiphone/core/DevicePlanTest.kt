package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.cenyiphone.core.TestData.FX
import pl.cenyiphone.core.TestData.H
import pl.cenyiphone.core.TestData.NOW

/** Kiedy telefon czyta sklep i co widać, gdy tym razem go nie czytał. */
class DevicePlanTest {

    private fun shop(name: String, market: Market = Market.PL) = DeviceShop(
        name = name, market = market, urls = listOf("https://example.com/$name"), sellerAllow = listOf(name),
        sellerMissing = "assume_shop", simFreeByDefault = true, defaultShipping = 0.0, assumeNewIfMissing = true,
        serverStatus = SourceState.ERROR,
    )

    private val rules = ProductRules(listOf("iphone 18 pro max"), 256, emptyMap(), emptySet())
    private val config = DeviceConfig(rules, listOf(shop("Currys", Market.UK), shop("x-kom"), shop("iSpot"), shop("MediaMarkt")))
    private val server = listOf(
        TestData.source(Market.UK, "Currys", SourceState.ERROR),
        TestData.source(Market.PL, "x-kom", SourceState.ERROR),
        TestData.source(Market.PL, "iSpot", SourceState.ERROR),
        TestData.source(Market.PL, "MediaMarkt", SourceState.OK),   // serwer czyta sam – telefon nie musi
    )
    private fun phone(name: String, market: Market, state: SourceState, at: Long) =
        SourceStatus(name, market, state, DEVICE_METHOD, if (state == SourceState.ERROR) "serwer: HTTP 403; telefon: brak połączenia" else null, at, 1)

    @Test fun manualRefreshRetriesFailedShopsAtOnce() {
        // 25 min temu: Currys przeczytany, x-kom błąd (np. utrata sieci), iSpot nigdy
        val previous = listOf(
            phone("Currys", Market.UK, SourceState.OK, NOW - 25 * 60_000L),
            phone("x-kom", Market.PL, SourceState.ERROR, NOW - 25 * 60_000L),
        )
        val manual = DevicePlan.shopsToRead(config, server, previous, NOW, manual = true).map { it.name }
        assertEquals(listOf("x-kom", "iSpot"), manual)   // nie czeka 30 min po nieudanej próbie
    }

    @Test fun successfulReadsRespectInterval() {
        val previous = listOf(phone("Currys", Market.UK, SourceState.OK, NOW - 40 * 60_000L))
        assertTrue("Currys" in DevicePlan.shopsToRead(config, server, previous, NOW, manual = true).map { it.name })
        assertTrue("Currys" !in DevicePlan.shopsToRead(config, server, previous, NOW, manual = false).map { it.name })
        val old = listOf(phone("Currys", Market.UK, SourceState.OK, NOW - 12 * H))
        assertTrue("Currys" in DevicePlan.shopsToRead(config, server, old, NOW, manual = false).map { it.name })
    }

    /** Błąd telefonu nie znika w kolejnym przebiegu bez odczytu – widać, co telefon dostał i kiedy. */
    @Test fun phoneErrorStaysVisibleUntilNextRead() {
        val feed = TestData.feed(
            offers = listOf(TestData.offer(market = Market.PL, shop = "MediaMarkt", price = 6799.0)),
            sources = listOf(TestData.source(Market.PL, "x-kom", SourceState.ERROR).copy(message = "HTTP 403")),
        )
        val failed = DeviceBatch(
            emptyList(),
            listOf(SourceStatus("x-kom", Market.PL, SourceState.ERROR, DEVICE_METHOD, "pobieranie trwało zbyt długo", NOW, 0)),
            NOW,
        )
        val s1 = PriceLogic.applySync(AppState(), feed, null, FX, null, NOW, failed)
        val later = NOW + 25 * 60_000L
        val s2 = PriceLogic.applySync(s1, feed.copy(generatedAt = later - H), null, FX, null, later, null)
        val st = s2.sources.single { it.shop == "x-kom" }
        assertEquals(SourceState.ERROR, st.state)
        assertTrue(st.message!!.contains("telefon: pobieranie trwało zbyt długo"))
        assertEquals(NOW, st.checkedAt)
        assertTrue(s2.primary.warnings.any { it.contains("telefon") })
    }

    /** Sklep, który odmawia (x-kom, HTTP 403): szary status, bez ostrzeżenia, stara cena zostaje, ponowienie przy każdym odświeżeniu. */
    @Test fun refusingShopIsBlockedNotError() {
        val feed = TestData.feed(
            offers = listOf(TestData.offer(market = Market.PL, shop = "MediaMarkt", price = 6799.0)),
            sources = listOf(TestData.source(Market.PL, "x-kom", SourceState.ERROR).copy(message = "HTTP 403")),
        )
        val ok = DeviceBatch(
            listOf(TestData.offer(market = Market.PL, shop = "x-kom", price = 6699.0).copy(source = DEVICE_METHOD)),
            listOf(SourceStatus("x-kom", Market.PL, SourceState.OK, DEVICE_METHOD, null, NOW, 1)),
            NOW,
        )
        val s1 = PriceLogic.applySync(AppState(), feed, null, FX, null, NOW, ok)
        val later = NOW + 2 * H
        val refused = DeviceBatch(
            emptyList(),
            listOf(SourceStatus("x-kom", Market.PL, SourceState.BLOCKED, DEVICE_METHOD, "sklep odmówił dostępu (HTTP 403)", later, 0)),
            later,
        )
        val s2 = PriceLogic.applySync(s1, feed.copy(generatedAt = later - H), null, FX, null, later, refused)
        val st = s2.sources.single { it.shop == "x-kom" }
        assertEquals(SourceState.BLOCKED, st.state)
        assertTrue(st.message!!.contains("telefon: sklep odmówił dostępu"))
        assertTrue(s2.primary.warnings.none { it.contains("x-kom") })
        assertEquals(6699.0, PriceLogic.best(Market.PL, s2.offers, s2.fx, later)!!.pricePln, 0.001)   // ostatnia poprawna cena
        assertTrue("x-kom" in DevicePlan.shopsToRead(config, server, s2.sources, later + 60_000L, manual = true).map { it.name })
        assertEquals(st, StateCodec.decode(StateCodec.encode(s2)).sources.single { it.shop == "x-kom" })
    }
}
