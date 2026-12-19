package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.cenyiphone.core.TestData.FX
import pl.cenyiphone.core.TestData.H
import pl.cenyiphone.core.TestData.NOW

/** Odczyt stron sklepów przez telefon: parsowanie schema.org, reguły dopasowania, robots.txt, scalanie. */
class DeviceFetchTest {

    private val rules = ProductRules(
        requireAll = listOf("iphone 18 pro max"),
        storageGb = 256,
        colors = mapOf("Black" to listOf("Czarny", "Deep Black"), "Silver" to listOf("Srebrny"), "Glacier" to listOf("Błękit lodowca")),
        gtins = emptySet(),
    )

    private fun shop(name: String, market: Market = Market.PL, sellerMissing: String = "assume_shop", simFree: Boolean = true) = DeviceShop(
        name = name, market = market, urls = listOf("https://example.com/p"), sellerAllow = listOf(name),
        sellerMissing = sellerMissing, simFreeByDefault = simFree, defaultShipping = 0.0, assumeNewIfMissing = true,
        serverStatus = SourceState.ERROR,
    )

    @Test fun parsesFirstPartyJsonLd() {
        val html = """<html><head><script type="application/ld+json">
            {"@context":"https://schema.org","@graph":[{"@type":"BreadcrumbList"},
             {"@type":"Product","name":"Smartfon Apple iPhone 18 Pro Max 256GB Czarny","gtin13":"0195951410999",
              "offers":{"@type":"Offer","price":"6599.00","priceCurrency":"PLN","availability":"https://schema.org/InStock",
              "itemCondition":"https://schema.org/NewCondition","seller":{"@type":"Organization","name":"x-kom"}}}]}
            </script></head><body></body></html>"""
        val raw = StructuredData.parse(html, "https://www.x-kom.pl/p/1")
        assertEquals(1, raw.size)
        val r = raw.single()
        assertEquals(6599.0, r.price!!, 0.0)
        assertEquals("PLN", r.currency)
        assertEquals("x-kom", r.seller)
        assertEquals(Availability.IN_STOCK, r.availability)
        assertEquals("new", r.condition)
        val (offer, reason) = Matching.evaluate(r, shop("x-kom"), rules, NOW)
        assertNotNull(reason, offer)
        assertEquals("Black", offer!!.color)
        assertEquals(DEVICE_METHOD, offer.source)
        assertTrue(PriceLogic.isValid(offer, NOW))
    }

    @Test fun marketplaceSellerFromPageTextIsRejected() {
        val html = """<script type="application/ld+json">{"@type":"Product","name":"Smartfon APPLE iPhone 18 Pro Max 5G 12 GB/ 256 GB Czarny",
            "offers":{"@type":"Offer","price":7757.00,"priceCurrency":"PLN","availability":"InStock"}}</script>
            <div><span>Sprzedaż i wysyłka przez</span> <a>Deluxury</a></div><div>Porównaj</div>"""
        val raw = StructuredData.parse(html, "https://mediamarkt.pl/pl/product/_x.html")
        assertEquals("Deluxury", raw.single().seller)
        val (offer, reason) = Matching.evaluate(raw.single(), shop("MediaMarkt"), rules, NOW)
        assertNull(offer)
        assertTrue(reason!!.contains("spoza listy"))
    }

    @Test fun aggregateOfferIsNeverTrusted() {
        val html = """<script type="application/ld+json">{"@type":"Product","name":"Apple iPhone 18 Pro Max 256GB Srebrny",
            "offers":{"@type":"AggregateOffer","lowPrice":"5999","highPrice":"7999","priceCurrency":"PLN"}}</script>"""
        val raw = StructuredData.parse(html, "https://www.euro.com.pl/x-256gb.bhtml")
        assertTrue(raw.single().aggregate)
        assertNull(Matching.evaluate(raw.single(), shop("RTV Euro AGD"), rules, NOW).first)
    }

    @Test fun metaFallbackForUkPage() {
        val html = """<meta property="og:title" content="APPLE iPhone 18 Pro Max - 256 GB, Glacier">
            <meta property="product:price:amount" content="1,279.00"><meta property="product:price:currency" content="GBP">
            <link itemprop="availability" href="https://schema.org/InStock">"""
        val raw = StructuredData.parse(html, "https://www.johnlewis.com/x/p1").single()
        assertEquals(1279.0, raw.price!!, 0.0)
        assertEquals("GBP", raw.currency)
        assertEquals(Availability.IN_STOCK, raw.availability)
        val (offer, _) = Matching.evaluate(raw, shop("John Lewis", Market.UK), rules, NOW)
        assertEquals("Glacier", offer!!.color)
    }

    @Test fun matchingRules() {
        fun ok(title: String, url: String = "https://a.pl/x") = Matching.productMismatch(RawOffer(title, 6799.0, "PLN", url), rules) == null
        assertTrue(ok("Apple iPhone 18 Pro Max 256GB Funkcje AI Błękit lodowca"))
        assertTrue(ok("Apple iPhone 18 Pro Max 256B Funkcje AI 6,9\" Błękit lodowca"))
        assertTrue(ok("Apple iPhone 18 Pro Max Czarny", "https://www.x-kom.pl/p/1-apple-iphone-18-pro-max-256gb-czarny.html"))
        assertFalse(ok("Apple iPhone 18 Pro 256GB"))
        assertFalse(ok("Apple iPhone 18 Pro Max 512GB"))
        assertFalse(ok("Apple iPhone 18 Pro Max 256GB odnowiony"))
        assertFalse(ok("Etui do iPhone 18 Pro Max 256GB"))
        assertFalse(ok("Apple iPhone 18 Pro Max 256GB z abonamentem"))
        assertEquals(1299.0, Matching.parsePrice("1,299.00")!!, 0.0)
        assertEquals(6799.0, Matching.parsePrice("6\u00a0799,00 zł")!!, 0.0)
        assertEquals(1299.0, Matching.parsePrice("1.299,00")!!, 0.0)
        // sklep bez domyślnego SIM-free wymaga potwierdzenia w nazwie
        val uk = RawOffer("APPLE iPhone 18 Pro Max - 256 GB, Black", 1249.0, "GBP", "https://www.currys.co.uk/x", seller = "Currys")
        assertNull(Matching.evaluate(uk, shop("Currys", Market.UK, simFree = false), rules, NOW).first)
        assertNotNull(Matching.evaluate(uk, shop("Currys", Market.UK, simFree = true), rules, NOW).first)
    }

    @Test fun sameOffersOnSeveralPagesAreDeduplicated() {
        val ld = """<script type="application/ld+json">[
            {"@type":"Product","name":"Apple iPhone 18 Pro Max 256 GB Czarny","offers":{"@type":"Offer","price":"6799","priceCurrency":"PLN","availability":"InStock"}},
            {"@type":"Product","name":"Apple iPhone 18 Pro Max 256 GB Srebrny","offers":{"@type":"Offer","price":"6799","priceCurrency":"PLN","availability":"InStock"}}]</script>"""
        val raws = StructuredData.parse(ld, "https://mediamarkt.pl/p/_apple-iphone-18-pro-max-256-gb-czarny-1.html") +
            StructuredData.parse(ld, "https://mediamarkt.pl/p/_apple-iphone-18-pro-max-256-gb-srebrny-2.html")
        val result = Matching.evaluateAll(raws, shop("MediaMarkt"), rules, NOW)
        assertEquals(2, result.offers.size)
        val byColor = result.offers.associate { it.color to it.url }
        assertTrue(byColor.getValue("Silver").contains("srebrny"))
        assertTrue(byColor.getValue("Black").contains("czarny"))
    }

    @Test fun robotsTxt() {
        val currys = """
            User-agent: *
            Disallow: /search
            Disallow: /*prefn=*
            Disallow: /*_*_
            Allow: /products*
            
            User-agent: BadBot
            Disallow: /
        """.trimIndent()
        val r = Robots.parse(currys, "cenyiphone")
        assertTrue(r.allows("/products/apple-iphone-18-pro-max-256-gb-black-10310313.html"))
        assertFalse(r.allows("/search?q=iphone"))
        assertFalse(r.allows("/c/phones?prefn=brand"))
        val specific = Robots.parse("User-agent: *\nDisallow:\n\nUser-agent: CenyiPhone\nDisallow: /p/\nAllow: /p/ok\$", "cenyiphone")
        assertFalse(specific.allows("/p/1.html"))
        assertTrue(specific.allows("/p/ok"))
        assertFalse(specific.allows("/p/ok/more"))
        assertTrue(Robots.parse("User-agent: *\nDisallow:", "cenyiphone").allows("/anything"))
        assertTrue(RobotsRules.ALLOW_ALL.allows("/x"))
    }

    @Test fun deviceConfigFromFeed() {
        val json = """{"product":{"requireAll":["iphone 18 pro max"],"storageGb":256,"colors":{"Black":["Czarny"]},"gtins":[]},
            "shops":[{"name":"Currys","market":"UK","urls":["https://www.currys.co.uk/products/a.html","http://insecure"],
                      "sellerAllow":["Currys"],"sellerMissing":"assume_shop","simFreeByDefault":true,"defaultShipping":0,"serverStatus":"error"},
                     {"name":"Bez adresów","market":"PL","urls":[]}]}"""
        val cfg = DeviceConfig.parse(json)!!
        assertEquals(1, cfg.shops.size)
        assertEquals(listOf("https://www.currys.co.uk/products/a.html"), cfg.shops.single().urls)
        assertEquals(SourceState.ERROR, cfg.shops.single().serverStatus)
        assertNull(DeviceConfig.parse("{zepsute"))
    }

    @Test fun phoneResultReplacesServerErrorAndSurvivesSkippedRuns() {
        val serverFeed = TestData.feed(
            offers = listOf(TestData.offer(market = Market.PL, shop = "MediaMarkt", price = 6799.0)),
            sources = listOf(
                TestData.source(Market.PL, "MediaMarkt", SourceState.OK),
                TestData.source(Market.UK, "Currys", SourceState.ERROR).copy(message = "HTTP 403"),
            ),
        )
        val phoneOffer = TestData.offer(market = Market.UK, shop = "Currys", price = 1249.0).copy(source = DEVICE_METHOD)
        val batch = DeviceBatch(
            offers = listOf(phoneOffer),
            sources = listOf(SourceStatus("Currys", Market.UK, SourceState.OK, DEVICE_METHOD, null, NOW, 1)),
            ranAt = NOW,
        )
        val s1 = PriceLogic.applySync(AppState(), serverFeed, null, FX, null, NOW, batch)
        assertNull(s1.lastError)
        assertEquals(1249.0 * 5.0, PriceLogic.best(Market.UK, s1.offers, s1.fx, NOW)!!.pricePln, 0.001)
        val currys = s1.sources.single { it.shop == "Currys" }
        assertEquals(SourceState.OK, currys.state)
        assertEquals(DEVICE_METHOD, currys.method)
        assertTrue(s1.primary.warnings.none { it.contains("Currys") })
        assertEquals(NOW, s1.deviceLastRun)

        // kolejny przebieg: serwer nadal zablokowany, telefon nie czytał (limit częstotliwości) → cena i status zostają
        val later = NOW + 6 * H
        val s2 = PriceLogic.applySync(s1, serverFeed.copy(generatedAt = later - H), null, FX, null, later, null)
        assertNotNull(PriceLogic.best(Market.UK, s2.offers, s2.fx, later))
        assertEquals(DEVICE_METHOD, s2.sources.single { it.shop == "Currys" }.method)

        // telefon też zablokowany → zostaje ostatnia poprawna cena, status = błąd z obu stron
        val failed = DeviceBatch(emptyList(), listOf(SourceStatus("Currys", Market.UK, SourceState.ERROR, DEVICE_METHOD, "HTTP 403", later, 0)), later)
        val s3 = PriceLogic.applySync(s2, serverFeed.copy(generatedAt = later - H), null, FX, null, later, failed)
        assertNotNull(PriceLogic.best(Market.UK, s3.offers, s3.fx, later))
        val st = s3.sources.single { it.shop == "Currys" }
        assertEquals(SourceState.ERROR, st.state)
        assertTrue(st.message!!.contains("serwer") && st.message!!.contains("telefon"))
    }
}
