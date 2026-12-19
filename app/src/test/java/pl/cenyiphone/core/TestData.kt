package pl.cenyiphone.core

import java.time.Instant

/** Dane testowe – wyłącznie dla testów jednostkowych, nigdy nie trafiają do aplikacji. */
object TestData {
    val NOW: Long = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()
    const val H = Rules.HOUR_MS

    val FX = FxRate(gbpPln = 5.0, source = "NBP", table = "245/A/NBP/2026", effectiveDate = "2026-12-18", fetchedAt = NOW)

    fun offer(
        market: Market = Market.PL,
        shop: String = "x-kom",
        price: Double = 6499.0,
        currency: String = market.currency,
        shipping: Double = 0.0,
        availability: Availability = Availability.IN_STOCK,
        condition: String = "new",
        simFree: Boolean = true,
        contract: Boolean = false,
        sellerVerified: Boolean = true,
        checkedAt: Long = NOW - H,
        url: String = "https://example.com/p/1",
        color: String? = "Glacier",
    ) = Offer(
        market = market, shop = shop, seller = shop, sellerVerified = sellerVerified,
        title = "Apple iPhone 18 Pro Max 256GB", color = color, price = price, currency = currency,
        shipping = shipping, availability = availability, availabilityText = null, condition = condition,
        simFree = simFree, contract = contract, url = url, checkedAt = checkedAt, source = "test",
    )

    fun source(market: Market, shop: String, state: SourceState) =
        SourceStatus(shop, market, state, "test", null, NOW, 0)

    fun feed(offers: List<Offer>, sources: List<SourceStatus>, generatedAt: Long = NOW - H, product: String = Rules.PRODUCT_ID) =
        ParsedFeed(Rules.FEED_SCHEMA, product, generatedAt, offers, sources, emptyList())
}

// Skróty do danych głównego wariantu (256 GB) – testy sprzed podziału na warianty.
val AppState.offers: List<Offer> get() = primary.offers
val AppState.sources: List<SourceStatus> get() = primary.sources
val AppState.history: List<HistoryEntry> get() = primary.history
val AppState.deviceLastRun: Long? get() = primary.deviceLastRun
