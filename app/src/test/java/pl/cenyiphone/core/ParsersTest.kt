package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.cenyiphone.core.TestData.NOW

class ParsersTest {

    private val feedJson = """
        {
          "schema": 1,
          "product": "iphone-18-pro-max-256",
          "generatedAt": "2026-12-18T05:17:42Z",
          "offers": [
            {"market":"UK","shop":"Currys","seller":"Currys","sellerVerified":true,
             "title":"APPLE iPhone 18 Pro Max - 256 GB, Glacier","color":"Glacier",
             "price":1299.0,"currency":"GBP","shipping":0,"availability":"in_stock",
             "availabilityText":"In stock","condition":"new","simFree":true,"contract":false,
             "url":"https://www.currys.co.uk/products/x","checkedAt":"2026-12-18T05:16:10Z","source":"awin-feed"},
            {"market":"PL","shop":"x-kom","price":"6799.00","currency":"pln",
             "url":"https://www.x-kom.pl/p/1","checkedAt":"2026-12-18T05:16:10+00:00"},
            {"market":"XX","shop":"?","price":1,"currency":"GBP","url":"https://a","checkedAt":"2026-12-18T05:16:10Z"},
            {"market":"PL","shop":"Morele","currency":"PLN","url":"https://b","checkedAt":"2026-12-18T05:16:10Z"}
          ],
          "sources": [
            {"shop":"Currys","market":"UK","status":"ok","method":"awin-feed","checkedAt":"2026-12-18T05:16:10Z","offers":1},
            {"shop":"Apple UK","market":"UK","status":"error","message":"HTTP 403 (blokada botów)"}
          ]
        }
    """.trimIndent()

    @Test fun parsesFeedAndSkipsBrokenOffers() {
        val f = FeedParser.parse(feedJson)
        assertEquals(2, f.offers.size)
        assertEquals(2, f.skipped.size)
        val currys = f.offers[0]
        assertEquals(Market.UK, currys.market)
        assertEquals(1299.0, currys.price, 0.0)
        assertEquals(Availability.IN_STOCK, currys.availability)
        assertTrue(currys.sellerVerified)
        val xkom = f.offers[1]
        assertEquals("PLN", xkom.currency)
        assertEquals(6799.0, xkom.price, 0.0)
        // brak pól = najbezpieczniejsze założenia → oferta zostanie odrzucona przez walidację
        assertFalse(xkom.sellerVerified)
        assertTrue(xkom.contract)
        assertTrue(PriceLogic.rejectionReason(xkom, NOW) != null)
        assertEquals(SourceState.ERROR, f.sources[1].state)
        assertEquals(FeedParser.parseInstant("2026-12-18T05:17:42Z"), f.generatedAt)
    }

    @Test fun rejectsWrongSchema() {
        try {
            FeedParser.parse("""{"schema":2,"product":"x","generatedAt":"2026-12-18T05:17:42Z"}""")
            fail("powinien rzucić wyjątek")
        } catch (e: FeedFormatException) { /* ok */ }
        try {
            FeedParser.parse("<html>Cloudflare</html>")
            fail("powinien rzucić wyjątek")
        } catch (e: FeedFormatException) { /* ok */ }
    }

    @Test fun parsesNbp() {
        val fx = FxParser.parseNbp(
            """{"table":"A","currency":"funt szterling","code":"GBP","rates":[{"no":"245/A/NBP/2026","effectiveDate":"2026-12-17","mid":4.8123}]}""",
            NOW,
        )
        assertEquals(4.8123, fx.gbpPln, 0.0)
        assertEquals("2026-12-17", fx.effectiveDate)
        assertEquals("245/A/NBP/2026", fx.table)
        assertEquals("NBP", fx.source)
    }

    @Test fun parsesEcbCsvCrossRate() {
        val csv = """
            KEY,FREQ,CURRENCY,CURRENCY_DENOM,EXR_TYPE,EXR_SUFFIX,TIME_PERIOD,OBS_VALUE,TITLE
            EXR.D.GBP.EUR.SP00.A,D,GBP,EUR,SP00,A,2026-12-17,0.8400,"UK pound sterling/Euro, daily"
            EXR.D.PLN.EUR.SP00.A,D,PLN,EUR,SP00,A,2026-12-17,4.2000,"Polish zloty/Euro, daily"
        """.trimIndent()
        val fx = FxParser.parseEcbCsv(csv, NOW)
        assertEquals(5.0, fx.gbpPln, 0.00001)
        assertEquals("ECB", fx.source)
        assertNull(fx.table)
    }

    @Test fun csvLineHandlesQuotes() {
        assertEquals(listOf("a", "b, c", "d\"e"), FxParser.parseCsvLine("a,\"b, c\",\"d\"\"e\""))
    }

    @Test fun stateRoundTrip() {
        val p256 = ProductData(
            offers = listOf(TestData.offer(), TestData.offer(market = Market.UK, shop = "Currys", price = 1299.0, color = null)),
            sources = listOf(TestData.source(Market.UK, "Currys", SourceState.OK)),
            history = listOf(HistoryEntry(Market.PL, NOW, 6499.0, 6499.0, "PLN", "x-kom")),
            feedGeneratedAt = NOW, warnings = listOf("sklep"), deviceConfigJson = "{}", deviceLastRun = NOW,
        )
        val p512 = ProductData(offers = listOf(TestData.offer(price = 7499.0)), feedError = "serwer: nie znaleziono feedu (HTTP 404)")
        val s = AppState(
            products = mapOf(Products.P256.id to p256, Products.P512.id to p512),
            fx = TestData.FX,
            lastSuccessAt = NOW, lastAttemptAt = NOW, lastError = null,
            warnings = listOf("uwaga"), refreshingSince = null,
        )
        assertEquals(s, StateCodec.decode(StateCodec.encode(s)))
        assertEquals(AppState(), StateCodec.decode("{zepsute"))
        assertEquals(AppState(), StateCodec.decode(null))
    }

    /** Stan zapisany przez wersję 1.0.5 (jeden produkt w korzeniu) trafia do wariantu 256 GB – bez utraty historii i ofert. */
    @Test fun migratesVersion1State() {
        val v1 = """{"v":1,"offers":[{"market":"PL","shop":"x-kom","seller":"x-kom","sellerVerified":true,"title":"Apple iPhone 18 Pro Max 256GB",
            "color":"Glacier","price":6799.0,"currency":"PLN","shipping":0.0,"availability":"in_stock","condition":"new","simFree":true,
            "contract":false,"url":"https://www.x-kom.pl/p/1","checkedAt":$NOW,"source":"device-structured-data"}],
            "sources":[{"shop":"x-kom","market":"PL","status":"ok","method":"device-structured-data","checkedAt":$NOW,"offers":1}],
            "fx":{"gbpPln":5.3,"source":"NBP","table":"246/A/NBP/2026","effectiveDate":"2026-12-18","fetchedAt":$NOW},
            "history":[{"market":"PL","at":$NOW,"pricePln":6799.0,"sourcePrice":6799.0,"currency":"PLN","shop":"x-kom"}],
            "feedGeneratedAt":$NOW,"lastSuccessAt":$NOW,"lastAttemptAt":$NOW,"lastError":null,"warnings":["PL · x-kom: błąd"],
            "deviceLastRun":$NOW,"alertBaselines":[{"market":"PL","pricePln":6799.0,"sourcePrice":6799.0,"level":"NONE","at":$NOW}]}"""
        val s = StateCodec.decode(v1)
        assertEquals(setOf(Products.P256.id), s.products.keys)
        assertEquals(1, s.primary.offers.size)
        assertEquals(1, s.primary.history.size)
        assertEquals(NOW, s.primary.feedGeneratedAt)
        assertEquals(NOW, s.primary.deviceLastRun)
        assertEquals(1, s.primary.alertBaselines.size)
        assertEquals(5.3, s.fx!!.gbpPln, 0.0)
        assertEquals(NOW, s.lastSuccessAt)
        assertTrue(s.product(Products.P512.id).offers.isEmpty())
    }

    @Test fun polishFormatting() {
        val nb = Format.NBSP
        assertEquals("6${nb}650${nb}zł", Format.plnWhole(6649.5))
        assertEquals("12${nb}345${nb}zł", Format.plnWhole(12345.0))
        assertEquals("1${nb}299,00${nb}GBP", Format.money(1299.0, "GBP"))
        assertEquals("6${nb}650,12", Format.amount2(6650.123))
        assertEquals("4,8123", Format.rate(4.81234))
        assertEquals("17.12.2026", Format.isoDateToPl("2026-12-17"))
    }

    @Test fun widgetSizesFitAndGrow() {
        val small = WidgetSizing.compute(110f, 40f)
        val typical = WidgetSizing.compute(160f, 70f)
        val wide = WidgetSizing.compute(250f, 90f)
        assertTrue(small.amountDp >= WidgetSizing.MIN_AMOUNT_DP)
        assertTrue(typical.amountDp > small.amountDp)
        assertTrue(wide.amountDp >= typical.amountDp)
        assertTrue(wide.amountDp <= WidgetSizing.MAX_AMOUNT_DP)
        assertTrue(typical.labelDp < typical.amountDp)
        // szacowana szerokość linii mieści się w treści widżetu
        val contentWidth = 160f - WidgetSizing.PADDING_START_DP - WidgetSizing.REFRESH_COLUMN_DP
        assertTrue(typical.amountDp * 6.2f + 5f <= contentWidth)
    }
}
