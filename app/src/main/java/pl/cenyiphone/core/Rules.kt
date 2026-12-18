package pl.cenyiphone.core

/** Progi cenowe (w PLN, cena końcowa z dostawą; dla UK – po przeliczeniu kursem). */
data class Thresholds(val good: Double, val veryGood: Double, val excellent: Double) {
    init {
        require(excellent <= veryGood && veryGood <= good) { "Progi muszą być malejące" }
    }

    fun levelFor(pricePln: Double): DealLevel = when {
        pricePln <= excellent -> DealLevel.EXCELLENT
        pricePln <= veryGood -> DealLevel.VERY_GOOD
        pricePln <= good -> DealLevel.GOOD
        else -> DealLevel.NONE
    }
}

object Rules {
    /** Identyfikator produktu, który musi zgadzać się z feedem serwera. */
    const val PRODUCT_ID = "iphone-18-pro-max-256"
    const val FEED_SCHEMA = 1

    /** Progi z wymagań – osobno dla każdego rynku (dziś identyczne). */
    val THRESHOLDS: Map<Market, Thresholds> = mapOf(
        Market.UK to Thresholds(good = 6500.0, veryGood = 6300.0, excellent = 6100.0),
        Market.PL to Thresholds(good = 6500.0, veryGood = 6300.0, excellent = 6100.0),
    )

    /**
     * Cena starsza niż tyle godzin nie jest pokazywana (ani w widżecie, ani jako najlepsza).
     * Serwer sprawdza ceny 2× dziennie, więc 72 h toleruje ~2 nieudane dni z rzędu,
     * ale nigdy nie pokazuje cen „sprzed tygodnia".
     */
    const val OFFER_MAX_AGE_HOURS = 72L

    /** Feed wygenerowany dawniej niż tyle godzin jest traktowany jak nieudana aktualizacja. */
    const val FEED_MAX_AGE_HOURS = 72L

    /** Kurs z datą obowiązywania starszą niż tyle dni nie jest używany (święta + weekend ≈ 5 dni). */
    const val FX_MAX_AGE_DAYS = 7L

    /** Kropka w widżecie jest zielona, gdy ostatnia poprawna aktualizacja jest młodsza niż tyle godzin. */
    const val FRESH_HOURS = 26L

    /** Strzałka trendu jest pokazywana tylko, gdy zmiana nastąpiła w ciągu tylu dni. */
    const val TREND_WINDOW_DAYS = 7L

    /** Zmiana ceny UK w PLN mniejsza niż to (przy tej samej cenie w GBP) to „szum kursowy" – bez wpisu w historii. */
    const val MIN_PLN_DELTA_FOR_HISTORY = 10.0

    const val HISTORY_MAX_ENTRIES = 400

    /** Powiadomienie o spadku najniższej ceny – od tylu złotych (poza wejściem w lepszy próg, które powiadamia zawsze). */
    const val ALERT_MIN_DROP_PLN = 100.0

    /** Po tylu ms flaga „odświeżanie" wygasa sama (np. gdy system zabił proces). */
    const val REFRESH_FLAG_TTL_MS = 4 * 60 * 1000L

    /** Odczyt stron sklepów przez telefon: automatycznie najwyżej co tyle godzin, ręcznie – co tyle minut. */
    const val DEVICE_AUTO_INTERVAL_HOURS = 11L
    const val DEVICE_MANUAL_INTERVAL_MINUTES = 30L

    /**
     * Zakresy sensowności – odrzucają akcesoria, raty miesięczne, ceny z umową
     * i oczywiste błędy feedu (np. 12,99 zł albo 129 900 zł).
     */
    val SANE_PRICE_RANGE: Map<String, ClosedFloatingPointRange<Double>> = mapOf(
        "GBP" to 700.0..2500.0,
        "PLN" to 3500.0..12000.0,
    )

    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS
}
