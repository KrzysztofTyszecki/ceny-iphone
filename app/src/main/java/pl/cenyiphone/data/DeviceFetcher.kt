package pl.cenyiphone.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
import java.util.concurrent.ConcurrentHashMap

/** Sklepy jednego wariantu (256 / 512 GB) do odczytania przez telefon. */
data class DeviceJob(val variantId: String, val product: ProductRules, val shops: List<DeviceShop>)

/**
 * Odczyt stron produktów bezpośrednio z telefonu – dla sklepów, które blokują serwer (GitHub).
 * Uprzejmie: respektuje robots.txt, przedstawia się uczciwym User-Agentem, do jednego sklepu wysyła zapytania
 * po kolei z kilkusekundową przerwą. Różne sklepy są czytane równolegle (każdy to inny serwer), więc cały odczyt
 * trwa mniej więcej tyle, co najwolniejszy sklep – ważne przy wolnym internecie (roaming).
 *
 * @param networkProblem sprawdza, czy aplikacja ma teraz internet (null = ma); bez internetu sklep jest
 *   oznaczany jako „nie sprawdzono", a nie jako błąd sklepu.
 */
class DeviceFetcher(private val networkProblem: () -> String? = { null }) {

    private companion object {
        const val AGENT_TOKEN = "cenyiphone"
        const val PAUSE_MS = 3_000L
        const val MAX_PAGE_BYTES = 6L * 1024 * 1024
        /** Strona sklepu przez wolny mobilny internet może pobierać się długo – osobny, dłuższy limit niż dla API. */
        const val PAGE_TIMEOUT_SECONDS = 90L
        const val PARALLEL_SHOPS = 4
    }

    // Stan jednego przebiegu. Każdym sklepem (serwerem) zajmuje się jedna korutyna, więc klucze się nie przeplatają.
    private val robots = ConcurrentHashMap<String, RobotsDecision>()
    private val lastHit = ConcurrentHashMap<String, Long>()
    /** Host, który odmówił (401/403/429) – w tym przebiegu nie wysyłamy do niego kolejnych zapytań. */
    private val refused = ConcurrentHashMap<String, String>()

    private sealed interface RobotsDecision {
        data class Allowed(val rules: RobotsRules) : RobotsDecision
        data class Blocked(val reason: String, val offline: Boolean = false, val refusal: Boolean = false) : RobotsDecision
    }

    /** Wynik jednego sklepu w jednym wariancie: status albo „nie sprawdzono" (brak internetu). */
    private class ShopResult(
        val variantId: String,
        val shopKey: String,
        val offers: List<Offer>,
        val status: SourceStatus?,
        val notChecked: String?,
    )

    /** Odczyt wszystkich wariantów naraz: sklep po sklepie równolegle, w sklepie najpierw 256 GB, potem 512 GB. */
    suspend fun runAll(jobs: List<DeviceJob>, deadline: Long): Map<String, DeviceBatch> {
        val startedAt = System.currentTimeMillis()
        val byShop = LinkedHashMap<String, MutableList<Pair<DeviceJob, DeviceShop>>>()
        for (job in jobs) for (shop in job.shops) byShop.getOrPut(shop.shopKey) { mutableListOf() } += job to shop

        val permits = Semaphore(PARALLEL_SHOPS)
        val results: List<ShopResult> = coroutineScope {
            byShop.values.map { tasks ->
                async {
                    permits.withPermit {
                        tasks.map { (job, shop) -> checkShop(job.variantId, shop, job.product, deadline, startedAt) }
                    }
                }
            }.awaitAll().flatten()
        }

        return jobs.associate { job ->
            val mine = results.filter { it.variantId == job.variantId }
            job.variantId to DeviceBatch(
                offers = mine.flatMap { it.offers },
                sources = mine.mapNotNull { it.status },
                ranAt = startedAt,
                notChecked = mine.filter { it.notChecked != null }.associate { it.shopKey to it.notChecked!! },
            )
        }
    }

    /** Jeden wariant (zgodność wsteczna, testy). */
    suspend fun run(product: ProductRules, shops: List<DeviceShop>, deadline: Long): DeviceBatch =
        runAll(listOf(DeviceJob("single", product, shops)), deadline).getValue("single")

    private suspend fun checkShop(
        variantId: String,
        shop: DeviceShop,
        product: ProductRules,
        deadline: Long,
        startedAt: Long,
    ): ShopResult {
        networkProblem()?.let { return ShopResult(variantId, shop.shopKey, emptyList(), null, it) }

        val raws = mutableListOf<RawOffer>()
        val errors = mutableListOf<String>()
        var offlineFailures = 0
        var refusals = 0 // sklep odmówił: 401/403/429 albo zakaz w robots.txt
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
                refusals++
                errors += refusal
                continue
            }
            val origin = "${uri.scheme}://${uri.host}"
            val decision = robots[origin] ?: loadRobots(origin).also { robots[origin] = it }
            if (decision is RobotsDecision.Blocked) {
                if (decision.offline) {
                    robots.remove(origin) // brak internetu to nie odpowiedź sklepu – spróbujemy ponownie
                    offlineFailures++
                } else if (decision.refusal) {
                    refusals++
                }
                errors += decision.reason
                continue
            }
            val path = (uri.rawPath ?: "/").ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
            if (decision is RobotsDecision.Allowed && !decision.rules.allows(path)) {
                refusals++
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
                    timeoutSeconds = PAGE_TIMEOUT_SECONDS,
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
                if (e is HttpException && e.code in REFUSAL_CODES) {
                    refused[uri.host] = message
                    refusals++
                }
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
            return ShopResult(variantId, shop.shopKey, emptyList(), null, networkProblem() ?: "brak internetu w telefonie podczas odczytu")
        }

        val evaluated = Matching.evaluateAll(raws, shop, product, System.currentTimeMillis())
        val status = when {
            evaluated.offers.isNotEmpty() ->
                SourceStatus(shop.name, shop.market, SourceState.OK, DEVICE_METHOD, null, startedAt, evaluated.offers.size)
            raws.isNotEmpty() -> SourceStatus(
                shop.name, shop.market, SourceState.NO_MATCH, DEVICE_METHOD,
                "telefon: brak oferty spełniającej kryteria (" +
                    evaluated.rejected.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key} ×${it.value}" } + ")",
                startedAt, 0,
            )
            else -> SourceStatus(
                // same odmowy sklepu (ew. z brakiem sieci) = „sklep blokuje odczyt", szary status zamiast błędu
                shop.name, shop.market,
                if (refusals > 0 && refusals + offlineFailures == shop.urls.size) SourceState.BLOCKED else SourceState.ERROR,
                DEVICE_METHOD,
                errors.groupingBy { it }.eachCount().entries.joinToString("; ") { if (it.value > 1) "${it.key} (×${it.value})" else it.key },
                startedAt, 0,
            )
        }
        return ShopResult(variantId, shop.shopKey, evaluated.offers, status, null)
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
                refusal = e is HttpException && e.code == 429,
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
