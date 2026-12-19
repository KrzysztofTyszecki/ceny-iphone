package pl.cenyiphone.data

import kotlinx.coroutines.delay
import pl.cenyiphone.core.DEVICE_METHOD
import pl.cenyiphone.core.DeviceBatch
import pl.cenyiphone.core.DeviceShop
import pl.cenyiphone.core.Market
import pl.cenyiphone.core.Matching
import pl.cenyiphone.core.Offer
import pl.cenyiphone.core.Offline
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
/**
 * @param networkProblem sprawdza, czy aplikacja ma teraz internet (null = ma); bez internetu sklep jest
 *   oznaczany jako „nie sprawdzono", a nie jako błąd sklepu.
 */
class DeviceFetcher(private val networkProblem: () -> String? = { null }) {

    private companion object {
        const val AGENT_TOKEN = "cenyiphone"
        const val PAUSE_MS = 3_000L
        const val MAX_PAGE_BYTES = 6L * 1024 * 1024
    }

    // Stan jednego przebiegu (wspólny dla wariantów 256 / 512 GB).
    private val robots = HashMap<String, RobotsDecision>()
    private val lastHit = HashMap<String, Long>()
    /** Host, który odmówił (401/403/429) – w tym przebiegu nie wysyłamy do niego kolejnych zapytań. */
    private val refused = HashMap<String, String>()

    private sealed interface RobotsDecision {
        data class Allowed(val rules: RobotsRules) : RobotsDecision
        data class Blocked(val reason: String, val offline: Boolean = false) : RobotsDecision
    }

    suspend fun run(product: ProductRules, shops: List<DeviceShop>, deadline: Long): DeviceBatch {
        val startedAt = System.currentTimeMillis()
        val offers = mutableListOf<Offer>()
        val sources = mutableListOf<SourceStatus>()
        val notChecked = LinkedHashMap<String, String>()

        for (shop in shops) {
            val problem = networkProblem()
            if (problem != null) {
                notChecked[shop.shopKey] = problem
                continue
            }
            checkShop(shop, product, deadline, startedAt, offers, sources, notChecked)
        }
        return DeviceBatch(offers, sources, startedAt, notChecked)
    }

    private suspend fun checkShop(
        shop: DeviceShop,
        product: ProductRules,
        deadline: Long,
        startedAt: Long,
        offers: MutableList<Offer>,
        sources: MutableList<SourceStatus>,
        notChecked: MutableMap<String, String>,
    ) {
            val raws = mutableListOf<RawOffer>()
            val errors = mutableListOf<String>()
            var offlineFailures = 0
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
                val refusal = refused[uri.host]
                if (refusal != null) {
                    errors += refusal
                    continue
                }
                val origin = "${uri.scheme}://${uri.host}"
                val decision = robots.getOrPut(origin) { loadRobots(origin) }
                if (decision is RobotsDecision.Blocked) {
                    if (decision.offline) {
                        robots.remove(origin) // brak internetu to nie odpowiedź sklepu – spróbujemy ponownie
                        offlineFailures++
                    }
                    errors += decision.reason
                    continue
                }
                val path = (uri.rawPath ?: "/").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
                if (decision is RobotsDecision.Allowed && !decision.rules.allows(path)) {
                    errors += "robots.txt sklepu nie pozwala automatom pobierać tej strony"
                    continue
                }
                politeWait(uri.host)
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
                    val e = html.exceptionOrNull() ?: Exception("błąd")
                    val message = if (e is HttpException && e.code in REFUSAL_CODES) {
                        "sklep odmówił dostępu (HTTP ${e.code}) – ponowię przy następnym odświeżeniu"
                    } else {
                        SyncRepository.describe(e)
                    }
                    if (e is HttpException && e.code in REFUSAL_CODES) refused[uri.host] = message
                    if (Offline.isOffline(e)) offlineFailures++
                    errors += message
                    continue
                }
                val parsed = StructuredData.parse(text, url)
                if (parsed.isEmpty()) errors += "brak danych o cenie na stronie (zmiana strony lub blokada)"
                raws += parsed
            }

            // Żadna strona nie dała się pobrać, bo telefon nie miał internetu → sklep nie był sprawdzony (to nie błąd sklepu).
            if (raws.isEmpty() && shop.urls.isNotEmpty() && offlineFailures == shop.urls.size) {
                notChecked[shop.shopKey] = networkProblem() ?: "brak internetu w telefonie podczas odczytu"
                return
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

    /**
     * robots.txt wg RFC 9309 (§2.3.1.3–2.3.1.4): odpowiedź 4xx (także 401/403) = plik „niedostępny",
     * czyli brak ograniczeń – wtedy pobieramy stronę produktu; jeśli sklep blokuje i ją, dostaniemy błąd HTTP.
     * 429, 5xx i błąd sieci = „nieosiągalny" → do następnej próby niczego nie pobieramy.
     */
    private suspend fun loadRobots(origin: String): RobotsDecision {
        politeWait(URI(origin).host)
        val result = attempt { Http.getText("$origin/robots.txt", accept = "text/plain", maxBytes = 512L * 1024) }
        result.getOrNull()?.let { return RobotsDecision.Allowed(Robots.parse(it, AGENT_TOKEN)) }
        val e = result.exceptionOrNull()
        return if (e is HttpException && e.code in 400..499 && e.code != 429) {
            RobotsDecision.Allowed(RobotsRules.ALLOW_ALL)
        } else {
            RobotsDecision.Blocked(
                "robots.txt chwilowo nieosiągalny (${SyncRepository.describe(e ?: Exception("błąd"))}) – ponowię przy następnym odświeżeniu",
                offline = Offline.isOffline(e),
            )
        }
    }

    private suspend fun politeWait(host: String) {
        val last = lastHit[host]
        if (last != null) {
            val wait = PAUSE_MS - (System.currentTimeMillis() - last)
            if (wait > 0) delay(wait)
        }
        lastHit[host] = System.currentTimeMillis()
    }
}

private val REFUSAL_CODES = setOf(401, 403, 429)
