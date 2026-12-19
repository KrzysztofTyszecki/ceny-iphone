package pl.cenyiphone.core

/** Monitorowany wariant: identyfikator feedu, plik na serwerze, progi cenowe, czy jest w widżecie. */
data class ProductSpec(
    val id: String,
    val label: String,
    val storageGb: Int,
    /** Nazwa pliku feedu na serwerze (obok prices.json). */
    val feedFile: String,
    val thresholds: Map<Market, Thresholds>,
    val onWidget: Boolean,
) {
    fun thresholds(market: Market): Thresholds = thresholds.getValue(market)

    fun best(market: Market, offers: List<Offer>, fx: FxRate?, now: Long): BestPrice? =
        PriceLogic.best(market, offers, fx, now, thresholds(market))
}

object Products {
    /** 256 GB – widżet + aplikacja. Progi z wymagań. */
    val P256 = ProductSpec(
        id = "iphone-18-pro-max-256",
        label = "256 GB",
        storageGb = 256,
        feedFile = "prices.json",
        thresholds = mapOf(
            Market.UK to Thresholds(good = 6500.0, veryGood = 6300.0, excellent = 6100.0),
            Market.PL to Thresholds(good = 6500.0, veryGood = 6300.0, excellent = 6100.0),
        ),
        onWidget = true,
    )

    /**
     * 512 GB – tylko aplikacja i powiadomienia. Progi przesunięte o różnicę ceny katalogowej
     * (PL: 7 799 zł zamiast 6 799 zł), czyli te same rabaty co dla 256 GB: −299 / −499 / −699 zł.
     */
    val P512 = ProductSpec(
        id = "iphone-18-pro-max-512",
        label = "512 GB",
        storageGb = 512,
        feedFile = "prices-512.json",
        thresholds = mapOf(
            Market.UK to Thresholds(good = 7500.0, veryGood = 7300.0, excellent = 7100.0),
            Market.PL to Thresholds(good = 7500.0, veryGood = 7300.0, excellent = 7100.0),
        ),
        onWidget = false,
    )

    val ALL: List<ProductSpec> = listOf(P256, P512)
    val PRIMARY: ProductSpec = P256

    fun byId(id: String?): ProductSpec? = ALL.firstOrNull { it.id == id }

    /** Adres feedu wariantu: ten sam katalog co ustawiony adres prices.json. */
    fun feedUrl(spec: ProductSpec, baseUrl: String): String {
        val base = baseUrl.trim()
        if (spec.feedFile == PRIMARY.feedFile || base.isEmpty()) return base
        return base.substringBeforeLast('/') + "/" + spec.feedFile
    }
}
