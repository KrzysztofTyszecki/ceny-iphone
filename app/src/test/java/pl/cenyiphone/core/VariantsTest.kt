package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.cenyiphone.core.TestData.FX
import pl.cenyiphone.core.TestData.H
import pl.cenyiphone.core.TestData.NOW

/** Dwa warianty: 256 GB (widżet) i 512 GB (tylko aplikacja). */
class VariantsTest {

    private fun rules(storage: Int) = ProductRules(
        requireAll = listOf("iphone 18 pro max"),
        storageGb = storage,
        colors = mapOf("Black" to listOf("Czarny"), "Burgundy" to listOf("Burgund")),
        gtins = emptySet(),
    )

    private val shop = DeviceShop(
        name = "MediaMarkt", market = Market.PL, urls = listOf("https://example.com/p"), sellerAllow = listOf("MediaMarkt"),
        sellerMissing = "assume_shop", simFreeByDefault = true, defaultShipping = 0.0, assumeNewIfMissing = true,
        serverStatus = SourceState.ERROR,
    )

    private fun raw(title: String, url: String) = RawOffer(
        title = title, price = 7799.0, currency = "PLN", url = url, availability = Availability.IN_STOCK, condition = "new",
    )

    @Test fun storageMatchingIsPerVariant() {
        val p512 = raw("APPLE iPhone 18 Pro Max 5G 512 GB Burgund MJXV4HX/A", "https://mediamarkt.pl/pl/product/_apple-iphone-18-pro-max-5g-512-gb-burgund-mjxv4hxa-1507385.html")
        val p256 = raw("APPLE iPhone 18 Pro Max 5G 256 GB Czarny MJXN4HX/A", "https://mediamarkt.pl/pl/product/_apple-iphone-18-pro-max-5g-256-gb-czarny-mjxn4hxa-1507379.html")
        val tb = raw("Apple iPhone 18 Pro Max 1TB Czarny", "https://example.com/p/1tb")

        assertNull(Matching.productMismatch(p512, rules(512)))
        assertNull(Matching.productMismatch(p256, rules(256)))
        assertNotNull(Matching.productMismatch(p256, rules(512)))
        assertNotNull(Matching.productMismatch(p512, rules(256)))
        assertNotNull(Matching.productMismatch(tb, rules(512)))

        // marketplace „12 GB/ 512 GB" (RAM + pamięć) to nadal 512 GB
        assertNull(Matching.productMismatch(raw("Smartfon APPLE iPhone 18 Pro Max 5G 12 GB/ 512 GB Czarny", "https://mediamarkt.pl/pl/product/_x.html"), rules(512)))

        val (offer, reason) = Matching.evaluate(p512, shop, rules(512), NOW)
        assertNotNull(reason, offer)
        assertEquals("Burgundy", offer!!.color)
    }

    @Test fun thresholdsArePerVariant() {
        val offers = listOf(TestData.offer(price = 7499.0))
        assertEquals(DealLevel.GOOD, Products.P512.best(Market.PL, offers, FX, NOW)!!.level)
        assertEquals(DealLevel.NONE, Products.P256.best(Market.PL, offers, FX, NOW)!!.level)
        assertEquals(DealLevel.EXCELLENT, Products.P512.best(Market.PL, listOf(TestData.offer(price = 7100.0)), FX, NOW)!!.level)
    }

    @Test fun feedUrlIsNextToPricesJson() {
        val base = "https://krzysztoftyszecki.github.io/ceny-iphone/prices.json"
        assertEquals(base, Products.feedUrl(Products.P256, base))
        assertEquals("https://krzysztoftyszecki.github.io/ceny-iphone/prices-512.json", Products.feedUrl(Products.P512, base))
        assertEquals("", Products.feedUrl(Products.P512, ""))
    }

    private fun feeds(f256: ParsedFeed?, f512: ParsedFeed?, e512: String? = null) = mapOf(
        Products.P256.id to PriceLogic.FeedResult(f256, if (f256 == null) "serwer chwilowo niedostępny (HTTP 503)" else null),
        Products.P512.id to PriceLogic.FeedResult(f512, e512 ?: if (f512 == null) "serwer: nie znaleziono feedu (HTTP 404) – sprawdź adres" else null),
    )

    private val f256 = TestData.feed(listOf(TestData.offer(price = 6799.0)), listOf(TestData.source(Market.PL, "x-kom", SourceState.OK)))
    private val f512 = TestData.feed(
        listOf(TestData.offer(price = 7799.0, url = "https://example.com/512")),
        listOf(TestData.source(Market.PL, "x-kom", SourceState.OK)),
        product = Products.P512.id,
    )

    @Test fun bothVariantsAreStoredSeparately() {
        val s = PriceLogic.applySync(AppState(), feeds(f256, f512), FX, null, NOW)
        assertNull(s.lastError)
        assertEquals(NOW, s.lastSuccessAt)
        assertEquals(6799.0, Products.P256.best(Market.PL, s.primary.offers, s.fx, NOW)!!.pricePln, 0.001)
        assertEquals(7799.0, Products.P512.best(Market.PL, s.product(Products.P512.id).offers, s.fx, NOW)!!.pricePln, 0.001)
        assertEquals(1, s.product(Products.P512.id).history.size)
        assertNull(s.product(Products.P512.id).feedError)
    }

    /** Brak feedu 512 GB (np. zanim serwer go opublikuje) nie psuje widżetu – błąd widać tylko w zakładce 512 GB. */
    @Test fun missing512FeedDoesNotFailWidget() {
        val first = PriceLogic.applySync(AppState(), feeds(f256, f512), FX, null, NOW)
        val later = NOW + 2 * H
        val s = PriceLogic.applySync(first, feeds(f256, null), FX, null, later)
        assertNull(s.lastError)
        assertEquals(later, s.lastSuccessAt)
        val d512 = s.product(Products.P512.id)
        assertTrue(d512.feedError!!.contains("404"))
        // ostatnia poprawna cena 512 GB zostaje (do 72 h)
        assertNotNull(Products.P512.best(Market.PL, d512.offers, s.fx, later))
    }

    @Test fun primaryFeedErrorStillFailsSync() {
        val s = PriceLogic.applySync(AppState(), feeds(null, f512), FX, null, NOW)
        assertTrue(s.lastError!!.contains("503"))
        assertNull(s.lastSuccessAt)
        assertNotNull(Products.P512.best(Market.PL, s.product(Products.P512.id).offers, s.fx, NOW))
    }

    @Test fun feedOfWrongVariantIsRejected() {
        // pod adresem 512 GB serwer omyłkowo podał feed 256 GB
        val s = PriceLogic.applySync(AppState(), feeds(f256, f256), FX, null, NOW)
        assertTrue(s.product(Products.P512.id).feedError!!.contains("innego produktu"))
        assertTrue(s.product(Products.P512.id).offers.isEmpty())
    }

    @Test fun deviceBatchGoesToItsVariant() {
        val batch = DeviceBatch(
            offers = listOf(TestData.offer(shop = "x-kom", price = 7399.0, checkedAt = NOW, url = "https://example.com/512-dev")),
            sources = listOf(SourceStatus("x-kom", Market.PL, SourceState.OK, DEVICE_METHOD, null, NOW, 1)),
            ranAt = NOW,
        )
        val s = PriceLogic.applySync(AppState(), feeds(f256, f512), FX, null, NOW, devices = mapOf(Products.P512.id to batch))
        assertEquals(7399.0, Products.P512.best(Market.PL, s.product(Products.P512.id).offers, s.fx, NOW)!!.pricePln, 0.001)
        assertEquals(6799.0, Products.P256.best(Market.PL, s.primary.offers, s.fx, NOW)!!.pricePln, 0.001)
        assertEquals(NOW, s.product(Products.P512.id).deviceLastRun)
        assertNull(s.primary.deviceLastRun)
    }
}
