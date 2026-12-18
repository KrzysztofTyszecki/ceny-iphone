package pl.cenyiphone.data

import kotlinx.coroutines.delay
import pl.cenyiphone.core.DEVICE_METHOD
import pl.cenyiphone.core.DeviceBatch
import pl.cenyiphone.core.DeviceShop
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.Matching
import pl.cenyiphone.core.Offer
import pl.cenyiphone.core.ProductRules
import pl.cenyiphone.core.RawOffer
import pl.cenyiphone.core.Robots
import pl.cenyiphone.core.RobotsRules
import pl.cenyiphone.core.SourceState
import pl.cenyiphone.core.SourceStatus
import pl.cenyiphone.core.StructuredData
import java.net.URI

/**
 * Odczyt stron produktów bezpośrednio z telefonu – dla sklepów, które blokują serwer (GitHub).
 * Uprzejmie: respektuje robots.txt, przedstawia się uczciwym User-Agentem, odpytuje strony po kolei
 * z kilkusekundową przerwą i najwyżej co kilka godzin (patrz Rules.DEVICE_*_INTERVAL_*).
 * OkHttp pobiera strony skompresowane (gzip) – typowo kilkaset KB na stronę.
 */
object DeviceFetcher {

    private const val AGENT_TOKEN = "cenyiphone"
    private const val PAUSE_MS = 3_000L
    private const val MAX_PAGE_BYTES = 6L * 1024 * 1024

    private sealed interface RobotsDecision {
        data class Allowed(val rules: RobotsRules) : RobotsDecision
        data class Blocked(val reason: String) : RobotsDecision
    }

    suspend fun run(product: ProductRules, shops: List<DeviceShop>, deadline: Long): DeviceBatch {
        val startedAt = System.currentTimeMillis()
        val robots = HashMap<String, RobotsDecision>()
        val lastHit = HashMap<String, Long>()
        val offers = mutableListOf<Offer>()
        val sources = mutableListOf<SourceStatus>()

        for (shop in shops) {
            val raws = mutableListOf<RawOffer>()
            val errors = mutableListOf<String>()
            for (url in shop.urls) {
                if (System.currentTimeMillis() > deadline) {
                    errors += "przekroczono limit czasu odświeżania"
                    break
                }
                val uri = runCatching { URI(url) }.getOrNull()
                if (uri?.host == null) {
                    errors += "błędny adres"
                    continue
                }
                val origin = "${uri.scheme}://${uri.host}"
                val decision = robots.getOrPut(origin) { loadRobots(origin, lastHit) }
                if (decision is RobotsDecision.Blocked) {
                    errors += decision.reason
                    continue
                }
                val path = (uri.rawPath ?: "/").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                if (decision is RobotsDecision.Allowed && !decision.rules.allows(path)) {
                    errors += "robots.txt sklepu nie pozwala automatom pobierać tej strony"
                    continue
                }
                politeWait(uri.host, lastHit)
                val html = attempt {
                    Http.getText(
                        url,
                        accept = "text/html,application/xhtml+xml",
                        maxBytes = MAX_PAGE_BYTES,
                        headers = mapOf("Accept-Language" to if (shop.market == Market.PL) "pl-PL,pl;q=0.9" else "en-GB,en;q=0.9"),
                    )
                }
                val text = html.getOrNull()
                if (text == null) {
                    errors += SyncRepository.describe(html.exceptionOrNull() ?: Exception("błąd"))
                    continue
                }
                val parsed = StructuredData.parse(text, url)
                if (parsed.isEmpty()) errors += "brak danych o cenie na stronie (zmiana strony lub blokada)"
                raws += parsed
            }

            val evaluated = Matching.evaluateAll(raws, shop, product, System.currentTimeMillis())
            offers += evaluated.offers
            sources += when {
                evaluated.offers.isNotEmpty() ->
                    SourceStatus(shop.name, shop.market, SourceState.OK, DEVICE_METHOD, null, startedAt, evaluated.offers.size)
                raws.isNotEmpty() -> SourceStatus(
                    shop.name, shop.market, SourceState.NO_MATCH, DEVICE_METHOD,
                    "telefon: brak oferty spełniającej kryteria (" +
                        evaluated.rejected.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key} ×${it.value}" } + ")",
                    startedAt, 0,
                )
                else -> SourceStatus(
                    shop.name, shop.market, SourceState.ERROR, DEVICE_METHOD,
                    errors.groupingBy { it }.eachCount().entries.joinToString("; ") { if (it.value > 1) "${it.key} (×${it.value})" else it.key },
                    startedAt, 0,
                )
            }
        }
        return DeviceBatch(offers, sources, startedAt)
    }

    /** robots.txt: 404 i inne 4xx = brak ograniczeń; 401/403, 5xx, błąd sieci = nie pobieramy (ostrożnie). */
    private suspend fun loadRobots(origin: String, lastHit: HashMap<String, Long>): RobotsDecision {
        politeWait(URI(origin).host, lastHit)
        val result = attempt { Http.getText("$origin/robots.txt", accept = "text/plain", maxBytes = 512L * 1024) }
        result.getOrNull()?.let { return RobotsDecision.Allowed(Robots.parse(it, AGENT_TOKEN)) }
        val e = result.exceptionOrNull()
        return if (e is HttpException && e.code in 400..499 && e.code != 401 && e.code != 403) {
            RobotsDecision.Allowed(RobotsRules.ALLOW_ALL)
        } else {
            RobotsDecision.Blocked("sklep blokuje automat – robots.txt niedostępny (${SyncRepository.describe(e ?: Exception("błąd"))})")
        }
    }

    private suspend fun politeWait(host: String, lastHit: HashMap<String, Long>) {
        val last = lastHit[host]
        if (last != null) {
            val wait = PAUSE_MS - (System.currentTimeMillis() - last)
            if (wait > 0) delay(wait)
        }
        lastHit[host] = System.currentTimeMillis()
    }
}
