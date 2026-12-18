package pl.cenyiphone.core

/** Punkt odniesienia powiadomień dla rynku – cena, przy której ostatnio powiadomiono (lub od której liczymy spadek). */
data class AlertBaseline(
    val market: Market,
    val pricePln: Double,
    val sourcePrice: Double,
    val level: DealLevel,
    val at: Long,
)

enum class AlertReason { DEAL, LEVEL_UP, DROP }

/** Jedno powiadomienie o promocji. */
data class PriceAlert(val reason: AlertReason, val best: BestPrice, val previousPln: Double?)

/**
 * Kiedy powiadamiać:
 *  - pierwsza cena w ogóle, o ile już jest promocją (≤ próg „dobra oferta"),
 *  - cena weszła w lepszy próg (np. z „standardowej" na „dobrą", z „dobrej" na „bardzo dobrą"),
 *  - najniższa cena spadła o co najmniej [Rules.ALERT_MIN_DROP_PLN] od punktu odniesienia
 *    (dla UK musi spaść cena w GBP – sam ruch kursu nie jest promocją).
 * Po wzroście ceny punkt odniesienia idzie w górę bez powiadomienia, więc kolejna obniżka znów powiadomi.
 */
object Alerts {

    fun evaluate(
        baselines: List<AlertBaseline>,
        bests: Map<Market, BestPrice?>,
        now: Long,
    ): Pair<List<PriceAlert>, List<AlertBaseline>> {
        val alerts = mutableListOf<PriceAlert>()
        val next = baselines.associateBy { it.market }.toMutableMap()
        for ((market, best) in bests) {
            if (best == null) continue // brak aktualnej ceny – nic nie zmieniamy
            val sourcePrice = PriceLogic.round2(best.offer.price + best.offer.shipping)
            val fresh = AlertBaseline(market, best.pricePln, sourcePrice, best.level, now)
            val base = next[market]
            if (base == null) {
                if (best.level != DealLevel.NONE) alerts += PriceAlert(AlertReason.DEAL, best, null)
                next[market] = fresh
                continue
            }
            val sourceDropped = market.currency != "GBP" || sourcePrice < base.sourcePrice - 0.005
            val drop = base.pricePln - best.pricePln
            when {
                best.level.ordinal > base.level.ordinal -> {
                    alerts += PriceAlert(AlertReason.LEVEL_UP, best, base.pricePln)
                    next[market] = fresh
                }
                drop >= Rules.ALERT_MIN_DROP_PLN && sourceDropped -> {
                    alerts += PriceAlert(AlertReason.DROP, best, base.pricePln)
                    next[market] = fresh
                }
                // wzrost (lub wypadnięcie z progu) – nowy punkt odniesienia, bez powiadomienia
                best.pricePln > base.pricePln + 0.005 || best.level.ordinal < base.level.ordinal -> next[market] = fresh
                // mniejszy spadek lub sam ruch kursu – punkt odniesienia bez zmian
                else -> Unit
            }
        }
        return alerts to next.values.sortedBy { it.market.ordinal }
    }
}
