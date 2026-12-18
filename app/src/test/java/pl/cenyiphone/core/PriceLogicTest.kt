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
import pl.cenyiphone.core.TestData.feed
import pl.cenyiphone.core.TestData.offer
import pl.cenyiphone.core.TestData.source

class PriceLogicTest {

    @Test fun acceptsCleanOffer() {
        assertNull(PriceLogic.rejectionReason(offer(), NOW))
    }

    @Test fun rejectsEverythingTheSpecExcludes() {
        val bad = listOf(
            offer(condition = "refurbished"),
            offer(condition = "used"),
            offer(simFree = false),
            offer(contract = true),
            offer(sellerVerified = false),
            offer(currency = "EUR"),
            offer(price = 49.0),                     // akcesorium / rata
            offer(price = 129_900.0),                // błąd feedu
            offer(url = "http://insecure.example"),
            offer(checkedAt = NOW - 73 * H),         // nieaktualna
            offer(checkedAt = NOW + 2 * H),          // z przyszłości
            offer(market = Market.UK, currency = "PLN"),
        )
        bad.forEach { assertNotNull("powinna być odrzucona: $it", PriceLogic.rejectionReason(it, NOW)) }
    }

    @Test fun convertsUkPriceWithShippingAtNbpRate() {
        val uk = offer(market = Market.UK, shop = "Currys", price = 1299.0, shipping = 4.99)
        assertEquals((1299.0 + 4.99) * 5.0, PriceLogic.pricePln(uk, FX, NOW)!!, 0.001)
    }

    @Test fun hidesUkPriceWithoutUsableRate() {
        val uk = offer(market = Market.UK, shop = "Currys", price = 1299.0)
        assertNull(PriceLogic.pricePln(uk, null, NOW))
        assertNull(PriceLogic.pricePln(uk, FX.copy(effectiveDate = "2026-12-01"), NOW))
        assertNull(PriceLogic.best(Market.UK, listOf(uk), null, NOW))
    }

    @Test fun bestIsCheapestPurchasableValidOffer() {
        val offers = listOf(
            offer(shop = "Media Expert", price = 6599.0),
            offer(shop = "x-kom", price = 6399.0, availability = Availability.OUT_OF_STOCK),
            offer(shop = "Morele", price = 6449.0, shipping = 15.0),
            offer(shop = "Allegro", price = 5999.0, sellerVerified = false),
        )
        val best = PriceLogic.best(Market.PL, offers, FX, NOW)!!
        assertEquals("Morele", best.offer.shop)
        assertEquals(6464.0, best.pricePln, 0.001)
        assertEquals(DealLevel.GOOD, best.level)
    }

    @Test fun thresholdBoundariesAreInclusive() {
        val t = Rules.THRESHOLDS.getValue(Market.PL)
        assertEquals(DealLevel.NONE, t.levelFor(6500.01))
        assertEquals(DealLevel.GOOD, t.levelFor(6500.0))
        assertEquals(DealLevel.GOOD, t.levelFor(6300.01))
        assertEquals(DealLevel.VERY_GOOD, t.levelFor(6300.0))
        assertEquals(DealLevel.EXCELLENT, t.levelFor(6100.0))
        assertEquals(DealLevel.EXCELLENT, t.levelFor(5000.0))
    }

    @Test fun mergeReplacesOkSourcesAndKeepsFailedOnes() {
        val oldCurrys = offer(market = Market.UK, shop = "Currys", price = 1299.0, checkedAt = NOW - 20 * H)
        val oldJl = offer(market = Market.UK, shop = "John Lewis", price = 1289.0, checkedAt = NOW - 20 * H)
        val oldAmazon = offer(market = Market.UK, shop = "Amazon UK", price = 1250.0, checkedAt = NOW - 20 * H)
        val oldExpired = offer(market = Market.UK, shop = "Apple UK", price = 1299.0, checkedAt = NOW - 80 * H)
        val newCurrys = offer(market = Market.UK, shop = "Currys", price = 1279.0)
        val f = feed(
            offers = listOf(newCurrys),
            sources = listOf(
                source(Market.UK, "Currys", SourceState.OK),
                source(Market.UK, "John Lewis", SourceState.ERROR),     // błąd → zostaje stara oferta
                source(Market.UK, "Amazon UK", SourceState.NO_MATCH),   // brak pasującej oferty → usuwamy
                source(Market.UK, "Apple UK", SourceState.ERROR),
            ),
        )
        val merged = PriceLogic.mergeOffers(listOf(oldCurrys, oldJl, oldAmazon, oldExpired), f, NOW)
        assertEquals(setOf("Currys" to 1279.0, "John Lewis" to 1289.0), merged.map { it.shop to it.price }.toSet())
    }

    @Test fun successfulSyncUpdatesTimestampsAndHistory() {
        val f = feed(listOf(offer(price = 6499.0)), listOf(source(Market.PL, "x-kom", SourceState.OK)))
        val s = PriceLogic.applySync(AppState(), f, null, FX, null, NOW)
        assertEquals(NOW, s.lastSuccessAt)
        assertEquals(NOW, s.lastAttemptAt)
        assertNull(s.lastError)
        assertEquals(1, s.history.size)
        assertEquals(6499.0, s.history.single().pricePln, 0.001)
    }

    @Test fun failedSyncKeepsLastGoodPricesAndReportsError() {
        val good = PriceLogic.applySync(
            AppState(),
            feed(listOf(offer(price = 6499.0, checkedAt = NOW - 7 * H)), listOf(source(Market.PL, "x-kom", SourceState.OK)), generatedAt = NOW - 7 * H),
            null, FX, null, NOW - 6 * H,
        )
        assertNull(good.lastError)
        val failed = PriceLogic.applySync(good, null, "HTTP 503", null, "timeout", NOW)
        assertEquals(NOW - 6 * H, failed.lastSuccessAt)
        assertEquals(NOW, failed.lastAttemptAt)
        assertEquals("HTTP 503", failed.lastError)
        assertEquals(6499.0, PriceLogic.best(Market.PL, failed.offers, failed.fx, NOW)!!.pricePln, 0.001)
        assertEquals(SyncIndicator.WARNING, PriceLogic.indicator(failed, NOW))
    }

    @Test fun pricesDisappearOnceTooOldEvenWithoutNewData() {
        val good = PriceLogic.applySync(
            AppState(), feed(listOf(offer(checkedAt = NOW - H)), listOf(source(Market.PL, "x-kom", SourceState.OK))), null, FX, null, NOW,
        )
        val later = NOW + 72 * H
        assertNull(PriceLogic.best(Market.PL, good.offers, good.fx, later))
    }

    @Test fun staleOrForeignFeedIsTreatedAsFailure() {
        val stale = feed(listOf(offer()), emptyList(), generatedAt = NOW - 80 * H)
        val s1 = PriceLogic.applySync(AppState(), stale, null, FX, null, NOW)
        assertNotNull(s1.lastError)
        assertTrue(s1.offers.isEmpty())

        val foreign = feed(listOf(offer()), emptyList(), product = "iphone-18-pro-256")
        val s2 = PriceLogic.applySync(AppState(), foreign, null, FX, null, NOW)
        assertNotNull(s2.lastError)
        assertTrue(s2.offers.isEmpty())
    }

    @Test fun missingRateHidesUkButKeepsPl() {
        val f = feed(
            listOf(offer(), offer(market = Market.UK, shop = "Currys", price = 1299.0)),
            listOf(source(Market.PL, "x-kom", SourceState.OK), source(Market.UK, "Currys", SourceState.OK)),
        )
        val s = PriceLogic.applySync(AppState(), f, null, null, "NBP i ECB niedostępne", NOW)
        assertNotNull(s.lastError)
        assertNotNull(PriceLogic.best(Market.PL, s.offers, s.fx, NOW))
        assertNull(PriceLogic.best(Market.UK, s.offers, s.fx, NOW))
    }

    @Test fun historyIgnoresSmallFxNoiseButRecordsRealChanges() {
        val uk = offer(market = Market.UK, shop = "Currys", price = 1299.0)
        val b1 = PriceLogic.best(Market.UK, listOf(uk), FX, NOW)!!
        var h = PriceLogic.updateHistory(emptyList(), b1, NOW)
        // kurs drgnął o 0,001 → ~1,3 zł różnicy, cena w GBP ta sama → brak wpisu
        val b2 = PriceLogic.best(Market.UK, listOf(uk), FX.copy(gbpPln = 5.001), NOW)!!
        h = PriceLogic.updateHistory(h, b2, NOW + H)
        assertEquals(1, h.size)
        // obniżka w sklepie → wpis + trend w dół
        val b3 = PriceLogic.best(Market.UK, listOf(uk.copy(price = 1249.0)), FX, NOW)!!
        h = PriceLogic.updateHistory(h, b3, NOW + 2 * H)
        assertEquals(2, h.size)
        assertEquals(Trend.DOWN, PriceLogic.trend(Market.UK, h, NOW + 3 * H))
        assertEquals(Trend.NONE, PriceLogic.trend(Market.UK, h, NOW + 9 * Rules.DAY_MS))
        assertEquals(Trend.NONE, PriceLogic.trend(Market.PL, h, NOW))
    }

    @Test fun equalPricesDoNotFlipShopOrAddHistory() {
        val mm = offer(shop = "MediaMarkt", price = 6799.0)
        val rtv = offer(shop = "RTV Euro AGD", price = 6799.0)
        val xkom = offer(shop = "x-kom", price = 6799.0)
        // ta sama cena w trzech sklepach, różna kolejność na liście → zawsze ten sam „najlepszy" sklep
        assertEquals("MediaMarkt", PriceLogic.best(Market.PL, listOf(rtv, xkom, mm), FX, NOW)!!.offer.shop)
        assertEquals("MediaMarkt", PriceLogic.best(Market.PL, listOf(mm, xkom, rtv), FX, NOW)!!.offer.shop)
        // zmiana sklepu przy tej samej cenie nie jest zmianą ceny
        var h = PriceLogic.updateHistory(emptyList(), PriceLogic.best(Market.PL, listOf(mm), FX, NOW), NOW)
        h = PriceLogic.updateHistory(h, PriceLogic.best(Market.PL, listOf(rtv), FX, NOW), NOW + H)
        assertEquals(1, h.size)
    }

    @Test fun indicatorStates() {
        assertEquals(SyncIndicator.NONE, PriceLogic.indicator(AppState(), NOW))
        assertEquals(SyncIndicator.REFRESHING, PriceLogic.indicator(AppState(refreshingSince = NOW - 10_000), NOW))
        // przeterminowana flaga odświeżania nie „wisi"
        assertEquals(SyncIndicator.NONE, PriceLogic.indicator(AppState(refreshingSince = NOW - 10 * 60_000), NOW))
        assertEquals(SyncIndicator.OK, PriceLogic.indicator(AppState(lastSuccessAt = NOW - H, lastAttemptAt = NOW - H), NOW))
        assertEquals(SyncIndicator.WARNING, PriceLogic.indicator(AppState(lastSuccessAt = NOW - 30 * H, lastAttemptAt = NOW - 30 * H), NOW))
        assertEquals(SyncIndicator.WARNING, PriceLogic.indicator(AppState(lastAttemptAt = NOW, lastError = "x"), NOW))
    }

    @Test fun fxAgeLimit() {
        assertTrue(PriceLogic.isFxUsable(FX.copy(effectiveDate = "2026-12-12"), NOW))
        assertFalse(PriceLogic.isFxUsable(FX.copy(effectiveDate = "2026-12-10"), NOW))
        assertFalse(PriceLogic.isFxUsable(FX.copy(gbpPln = 0.2), NOW))
    }
}
