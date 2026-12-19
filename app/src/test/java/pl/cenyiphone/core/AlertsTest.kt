package pl.cenyiphone.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.cenyiphone.core.TestData.FX
import pl.cenyiphone.core.TestData.H
import pl.cenyiphone.core.TestData.NOW
import pl.cenyiphone.core.TestData.offer

class AlertsTest {

    private fun pl(price: Double, shop: String = "x-kom") = PriceLogic.best(Market.PL, listOf(offer(shop = shop, price = price)), FX, NOW)
    private fun uk(gbp: Double, fx: FxRate = FX) =
        PriceLogic.best(Market.UK, listOf(offer(market = Market.UK, shop = "Currys", price = gbp)), fx, NOW)

    @Test fun firstPriceNotifiesOnlyWhenAlreadyADeal() {
        val (a1, b1) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6799.0)), NOW)
        assertTrue(a1.isEmpty())
        assertEquals(6799.0, b1.single().pricePln, 0.001)
        val (a2, _) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6449.0)), NOW)
        assertEquals(AlertReason.DEAL, a2.single().reason)
    }

    @Test fun smallDropIsQuietBigDropNotifiesAndRearmsAfterRise() {
        var (alerts, base) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6799.0)), NOW)
        Alerts.evaluate(base, mapOf(Market.PL to pl(6749.0)), NOW + H).let { (a, b) -> alerts = a; base = b }
        assertTrue("−50 zł to za mało", alerts.isEmpty())
        Alerts.evaluate(base, mapOf(Market.PL to pl(6689.0)), NOW + 2 * H).let { (a, b) -> alerts = a; base = b }
        assertEquals(AlertReason.DROP, alerts.single().reason)
        assertEquals(6799.0, alerts.single().previousPln!!, 0.001)
        // ta sama cena przy kolejnym sprawdzeniu – bez powtórki
        Alerts.evaluate(base, mapOf(Market.PL to pl(6689.0)), NOW + 3 * H).let { (a, b) -> alerts = a; base = b }
        assertTrue(alerts.isEmpty())
        // promocja się skończyła, potem wróciła – znów powiadomienie
        Alerts.evaluate(base, mapOf(Market.PL to pl(6799.0)), NOW + 4 * H).let { (a, b) -> alerts = a; base = b }
        assertTrue(alerts.isEmpty())
        Alerts.evaluate(base, mapOf(Market.PL to pl(6689.0)), NOW + 5 * H).let { (a, _) -> alerts = a }
        assertEquals(1, alerts.size)
    }

    @Test fun crossingAThresholdAlwaysNotifies() {
        val (_, base) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6549.0)), NOW)
        val (alerts, _) = Alerts.evaluate(base, mapOf(Market.PL to pl(6499.0)), NOW + H)   // −50 zł, ale wejście w „dobrą"
        assertEquals(AlertReason.LEVEL_UP, alerts.single().reason)
        assertEquals(DealLevel.GOOD, alerts.single().best.level)
    }

    @Test fun exchangeRateMovesAloneDoNotNotify() {
        val (_, base) = Alerts.evaluate(emptyList(), mapOf(Market.UK to uk(1299.0, FX.copy(gbpPln = 5.30))), NOW)
        val (alerts, _) = Alerts.evaluate(base, mapOf(Market.UK to uk(1299.0, FX.copy(gbpPln = 5.20))), NOW + H)  // −130 zł z kursu
        assertTrue(alerts.isEmpty())
        val (alerts2, _) = Alerts.evaluate(base, mapOf(Market.UK to uk(1249.0, FX.copy(gbpPln = 5.30))), NOW + H) // −265 zł w sklepie
        assertEquals(AlertReason.DROP, alerts2.single().reason)
    }

    @Test fun missingPriceKeepsBaseline() {
        val (_, base) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6799.0)), NOW)
        val (alerts, base2) = Alerts.evaluate(base, mapOf(Market.PL to null), NOW + H)
        assertTrue(alerts.isEmpty())
        assertEquals(base, base2)
    }

    @Test fun baselinesSurviveStateRoundTrip() {
        val (_, base) = Alerts.evaluate(emptyList(), mapOf(Market.PL to pl(6449.0), Market.UK to uk(1299.0)), NOW)
        val s = AppState(products = mapOf(Products.P512.id to ProductData(alertBaselines = base)))
        assertEquals(s, StateCodec.decode(StateCodec.encode(s)))
    }
}
