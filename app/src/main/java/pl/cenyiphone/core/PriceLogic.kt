package pl.cenyiphone.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.round

/**
 * Cała logika „co wolno pokazać" – czysta, deterministyczna, z jawnym `now`.
 * Aplikacja i widżet korzystają wyłącznie z tych funkcji.
 */
object PriceLogic {

    private val WARSAW: ZoneId = ZoneId.of("Europe/Warsaw")

    private val AVAILABILITY_RANK = mapOf(
        Availability.IN_STOCK to 0, Availability.LIMITED to 1, Availability.PREORDER to 2,
        Availability.UNKNOWN to 3, Availability.OUT_OF_STOCK to 4,
    )

    // ---------------------------------------------------------------- walidacja

    /** Zwraca powód odrzucenia oferty albo null, jeżeli oferta spełnia wszystkie warunki. */
    fun rejectionReason(o: Offer, now: Long): String? {
        val expectedCurrency = o.market.currency
        return when {
            o.currency != expectedCurrency -> "waluta ${o.currency}, oczekiwano $expectedCurrency"
            !o.condition.equals("new", ignoreCase = true) -> "stan: ${o.condition} (tylko nowe)"
            !o.simFree -> "nie SIM-free / z blokadą"
            o.contract -> "oferta z umową operatora"
            !o.sellerVerified -> "niezweryfikowany sprzedawca: ${o.seller}"
            o.price.isNaN() || o.price <= 0.0 -> "brak ceny"
            o.shipping.isNaN() || o.shipping < 0.0 -> "błędny koszt dostawy"
            o.price !in (Rules.SANE_PRICE_RANGE[o.currency] ?: return "nieobsługiwana waluta") ->
                "cena poza zakresem sensowności"
            !o.url.startsWith("https://") -> "brak bezpiecznego linku do produktu"
            o.checkedAt > now + 10 * 60_000L -> "data weryfikacji z przyszłości"
            now - o.checkedAt > Rules.OFFER_MAX_AGE_HOURS * Rules.HOUR_MS -> "cena nieaktualna (starsza niż ${Rules.OFFER_MAX_AGE_HOURS} h)"
            else -> null
        }
    }

    fun isValid(o: Offer, now: Long): Boolean = rejectionReason(o, now) == null

    fun isFxUsable(fx: FxRate?, now: Long): Boolean {
        if (fx == null || fx.gbpPln.isNaN() || fx.gbpPln !in 3.0..10.0) return false
        val effective = runCatching { LocalDate.parse(fx.effectiveDate) }.getOrNull() ?: return false
        val today = Instant.ofEpochMilli(now).atZone(WARSAW).toLocalDate()
        val ageDays = ChronoUnit.DAYS.between(effective, today)
        return ageDays in -1..Rules.FX_MAX_AGE_DAYS
    }

    // ---------------------------------------------------------------- ceny

    fun round2(v: Double): Double = round(v * 100.0) / 100.0

    /** Cena końcowa w PLN (z dostawą). Dla UK wymaga używalnego kursu, inaczej null. */
    fun pricePln(o: Offer, fx: FxRate?, now: Long): Double? = when (o.currency) {
        "PLN" -> round2(o.price + o.shipping)
        "GBP" -> if (isFxUsable(fx, now)) round2((o.price + o.shipping) * fx!!.gbpPln) else null
        else -> null
    }

    /** Wszystkie ważne oferty rynku, posortowane od najtańszej (dostępne przed niedostępnymi). */
    fun validOffers(market: Market, offers: List<Offer>, fx: FxRate?, now: Long): List<Pair<Offer, Double?>> =
        offers.asSequence()
            .filter { it.market == market && isValid(it, now) }
            .map { it to pricePln(it, fx, now) }
            .sortedWith(
                compareBy<Pair<Offer, Double?>>(
                    { !it.first.availability.purchasable },
                    { it.second ?: Double.MAX_VALUE },
                    { it.first.price + it.first.shipping },
                    // remis cenowy: stała kolejność, żeby „najlepszy sklep" nie skakał między przebiegami
                    { AVAILABILITY_RANK.getValue(it.first.availability) },
                    { it.first.shop.lowercase() },
                    { it.first.color?.lowercase() ?: "" },
                )
            )
            .toList()

    /** Najniższa zweryfikowana, kupowalna cena rynku – albo null, gdy nie ma czego pokazać. */
    fun best(
        market: Market,
        offers: List<Offer>,
        fx: FxRate?,
        now: Long,
        thresholds: Thresholds = Products.PRIMARY.thresholds(market),
    ): BestPrice? {
        val (offer, pln) = validOffers(market, offers, fx, now)
            .firstOrNull { it.first.availability.purchasable && it.second != null } ?: return null
        return BestPrice(offer, pln!!, thresholds.levelFor(pln))
    }

    // ---------------------------------------------------------------- scalanie

    /**
     * Scala oferty z nowego feedu z poprzednimi:
     *  - źródło OK / NO_MATCH / DISABLED → jego stare oferty są zastępowane (lub usuwane),
     *  - źródło z błędem → zostają ostatnie poprawne oferty (dopóki nie przekroczą limitu wieku),
     *  - oferty przeterminowane są usuwane.
     */
    fun mergeOffers(previous: List<Offer>, feed: ParsedFeed, now: Long): List<Offer> {
        val refreshed = HashSet<String>()
        feed.sources.filter { it.state != SourceState.ERROR }.forEach { refreshed += it.shopKey }
        feed.offers.forEach { refreshed += it.shopKey }
        val kept = previous.filter { it.shopKey !in refreshed }
        return (kept + feed.offers).filter { now - it.checkedAt <= Rules.OFFER_MAX_AGE_HOURS * Rules.HOUR_MS }
    }

    // ---------------------------------------------------------------- historia i trend

    fun updateHistory(history: List<HistoryEntry>, best: BestPrice?, now: Long): List<HistoryEntry> {
        if (best == null) return history
        val market = best.offer.market
        val last = history.lastOrNull { it.market == market }
        val sourcePrice = round2(best.offer.price + best.offer.shipping)
        // Zmiana sklepu przy tej samej cenie to nie zmiana ceny – nie trafia do historii.
        val changed = last == null ||
            abs(last.sourcePrice - sourcePrice) >= 0.01 ||
            abs(last.pricePln - best.pricePln) >= Rules.MIN_PLN_DELTA_FOR_HISTORY
        if (!changed) return history
        val entry = HistoryEntry(market, now, best.pricePln, sourcePrice, best.offer.currency, best.offer.shop)
        return (history + entry).takeLast(Rules.HISTORY_MAX_ENTRIES)
    }

    /** Kierunek ostatniej zmiany najniższej ceny (jeśli nastąpiła w ostatnich dniach). */
    fun trend(market: Market, history: List<HistoryEntry>, now: Long): Trend {
        val entries = history.filter { it.market == market }
        if (entries.size < 2) return Trend.NONE
        val last = entries[entries.size - 1]
        val prev = entries[entries.size - 2]
        if (now - last.at > Rules.TREND_WINDOW_DAYS * Rules.DAY_MS) return Trend.NONE
        val delta = last.pricePln - prev.pricePln
        return when {
            delta <= -0.5 -> Trend.DOWN
            delta >= 0.5 -> Trend.UP
            else -> Trend.NONE
        }
    }

    // ---------------------------------------------------------------- status

    fun indicator(state: AppState, now: Long): SyncIndicator {
        val refreshing = state.refreshingSince
        return when {
            refreshing != null && now - refreshing in 0..Rules.REFRESH_FLAG_TTL_MS -> SyncIndicator.REFRESHING
            state.lastAttemptAt == null && state.lastSuccessAt == null -> SyncIndicator.NONE
            state.lastError != null -> SyncIndicator.WARNING
            state.lastSuccessAt == null -> SyncIndicator.WARNING
            now - state.lastSuccessAt > Rules.FRESH_HOURS * Rules.HOUR_MS -> SyncIndicator.WARNING
            else -> SyncIndicator.OK
        }
    }

    // ---------------------------------------------------------------- jeden przebieg synchronizacji

    /** Wynik pobrania feedu jednego wariantu. */
    data class FeedResult(val feed: ParsedFeed?, val error: String?)

    /** Uproszczona wersja dla jednego (głównego) wariantu – używana w testach. */
    fun applySync(
        prev: AppState,
        feed: ParsedFeed?,
        feedError: String?,
        fx: FxRate?,
        fxError: String?,
        now: Long,
        device: DeviceBatch? = null,
    ): AppState = applySync(
        prev = prev,
        feeds = mapOf(Products.PRIMARY.id to FeedResult(feed, feedError)),
        fx = fx,
        fxError = fxError,
        now = now,
        devices = device?.let { mapOf(Products.PRIMARY.id to it) } ?: emptyMap(),
    )

    /**
     * Wylicza nowy stan po próbie aktualizacji wszystkich wariantów.
     * Błąd głównego wariantu (widżet) lub brak kursu = nieudana aktualizacja (żółta kropka);
     * błąd innego wariantu jest pokazywany tylko w jego zakładce.
     */
    fun applySync(
        prev: AppState,
        feeds: Map<String, FeedResult>,
        fx: FxRate?,
        fxError: String?,
        now: Long,
        devices: Map<String, DeviceBatch> = emptyMap(),
    ): AppState {
        val newFx = fx ?: prev.fx
        val fxOk = isFxUsable(newFx, now)

        var products = prev.products
        var primaryProblem: String? = null
        for (spec in Products.ALL) {
            val result = feeds[spec.id] ?: continue
            val (data, problem) = applyProduct(spec, prev.product(spec.id), result, newFx, now, devices[spec.id])
            products = products + (spec.id to data)
            if (spec == Products.PRIMARY) primaryProblem = problem
        }

        val warnings = mutableListOf<String>()
        if (fx == null && fxError != null && fxOk) warnings += "Kurs GBP/PLN: $fxError – użyto ostatniego poprawnego kursu."

        val error: String? = when {
            primaryProblem != null -> primaryProblem
            !fxOk -> "brak aktualnego kursu GBP/PLN" + (fxError?.let { " ($it)" } ?: "") + " – cena UK ukryta"
            else -> null
        }

        return prev.copy(
            products = products,
            fx = newFx,
            lastSuccessAt = if (error == null) now else prev.lastSuccessAt,
            lastAttemptAt = now,
            lastError = error,
            warnings = warnings,
            refreshingSince = null,
        )
    }

    /** Jeden wariant: scalenie ofert z feedu i z telefonu, historia, statusy. Zwraca dane i ewentualny problem z feedem. */
    private fun applyProduct(
        spec: ProductSpec,
        prev: ProductData,
        result: FeedResult,
        fx: FxRate?,
        now: Long,
        device: DeviceBatch?,
    ): Pair<ProductData, String?> {
        val feed = result.feed
        var feedProblem: String? = when {
            feed == null -> result.error ?: "nie udało się pobrać danych z serwera"
            feed.generatedAt > now + 10 * 60_000L -> "feed ma datę z przyszłości – odrzucono"
            now - feed.generatedAt > Rules.FEED_MAX_AGE_HOURS * Rules.HOUR_MS ->
                "serwer nie aktualizuje cen od ponad ${Rules.FEED_MAX_AGE_HOURS} h"
            else -> null
        }
        if (feedProblem == null && feed!!.product != spec.id) {
            feedProblem = "feed dotyczy innego produktu (${feed.product})"
        }
        val feedUsable = feedProblem == null

        var offers = if (feedUsable) mergeOffers(prev.offers, feed!!, now)
        else prev.offers.filter { now - it.checkedAt <= Rules.OFFER_MAX_AGE_HOURS * Rules.HOUR_MS }
        val serverSources = if (feedUsable) feed!!.sources else prev.sources
        val sources = mergeDeviceSources(serverSources, prev.sources, device, now)
        if (device != null) {
            offers = mergeOffers(offers, ParsedFeed(Rules.FEED_SCHEMA, spec.id, device.ranAt, device.offers, device.sources, emptyList()), now)
        }

        val warnings = mutableListOf<String>()
        sources.filter { it.state == SourceState.ERROR }.forEach {
            warnings += "${it.market.code} · ${it.shop}: ${it.message ?: "błąd źródła"} (zachowano ostatnią poprawną cenę, jeśli jest aktualna)"
        }
        if (feedUsable && feed!!.skipped.isNotEmpty()) warnings += "Pominięto ${feed.skipped.size} ofert(y) o błędnym formacie."

        var history = prev.history
        for (m in Market.entries) history = updateHistory(history, spec.best(m, offers, fx, now), now)

        return prev.copy(
            offers = offers,
            sources = sources,
            history = history,
            feedGeneratedAt = if (feedUsable) feed!!.generatedAt else prev.feedGeneratedAt,
            feedError = feedProblem,
            warnings = warnings,
            deviceConfigJson = (if (feedUsable) feed!!.deviceJson else null) ?: prev.deviceConfigJson,
            // Przebieg bez żadnego sprawdzonego sklepu (np. brak internetu) nie przesuwa terminu następnego odczytu.
            deviceLastRun = device?.takeIf { it.sources.isNotEmpty() }?.ranAt ?: prev.deviceLastRun,
        ) to feedProblem
    }

    /**
     * Statusy źródeł po odczycie przez telefon: wynik telefonu zastępuje błąd serwera dla tego sklepu.
     * Gdy telefon w tym przebiegu nie czytał stron (limit częstotliwości), zostaje jego ostatni udany status.
     */
    fun mergeDeviceSources(server: List<SourceStatus>, previous: List<SourceStatus>, device: DeviceBatch?, now: Long): List<SourceStatus> {
        val maxAge = Rules.OFFER_MAX_AGE_HOURS * Rules.HOUR_MS
        val byKey = device?.sources?.associateBy { it.shopKey } ?: emptyMap()
        val merged = server.map { s ->
            val d = byKey[s.shopKey]
            when {
                d != null && d.state == SourceState.ERROR ->
                    d.copy(message = "serwer: ${s.message ?: "błąd"}; telefon: ${d.message ?: "błąd"}")
                d != null -> d
                s.state != SourceState.ERROR -> s
                // Telefon tym razem nie sprawdzał sklepu (odstęp czasu albo brak internetu): zostaje ostatni wynik
                // telefonu z najwyżej 72 h – udany (z ceną) albo błąd z jego opisem i godziną, żeby było widać, co się stało.
                else -> {
                    val lastPhone = previous.firstOrNull {
                        it.shopKey == s.shopKey && it.method == DEVICE_METHOD && it.checkedAt != null && now - it.checkedAt <= maxAge
                    }
                    val reason = device?.notChecked?.get(s.shopKey)
                    when {
                        lastPhone != null && lastPhone.state != SourceState.ERROR -> lastPhone
                        reason != null -> s.copy(message = "serwer: ${s.message ?: "błąd"}; telefon: nie sprawdzono – $reason")
                        lastPhone != null -> lastPhone
                        else -> s
                    }
                }
            }
        }
        return merged + (device?.sources ?: emptyList()).filter { d -> server.none { it.shopKey == d.shopKey } }
    }
}
