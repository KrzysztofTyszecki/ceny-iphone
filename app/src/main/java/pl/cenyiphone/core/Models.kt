package pl.cenyiphone.core

/**
 * Czysty model domenowy (bez zależności od Androida) – dzięki temu cała logika
 * walidacji, scalania i progów cenowych jest testowana zwykłymi testami JVM.
 */

enum class Market(val code: String, val flag: String, val shortLabel: String, val longLabel: String, val currency: String) {
    UK("UK", "\uD83C\uDDEC\uD83C\uDDE7", "UK", "Wielka Brytania", "GBP"),
    PL("PL", "\uD83C\uDDF5\uD83C\uDDF1", "PL", "Polska", "PLN");

    companion object {
        fun fromCode(code: String?): Market? = entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
    }
}

enum class Availability(val code: String, val labelPl: String, val purchasable: Boolean) {
    IN_STOCK("in_stock", "dostępny", true),
    LIMITED("limited", "ograniczona dostępność", true),
    PREORDER("preorder", "przedsprzedaż", true),
    OUT_OF_STOCK("out_of_stock", "niedostępny", false),
    UNKNOWN("unknown", "dostępność nieznana", true);

    companion object {
        fun fromCode(code: String?): Availability =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: UNKNOWN
    }
}

/** Jedna zweryfikowana oferta sklepu – w walucie źródłowej. */
data class Offer(
    val market: Market,
    val shop: String,
    val seller: String,
    val sellerVerified: Boolean,
    val title: String,
    val color: String?,
    /** Cena w walucie źródłowej (GBP dla UK, PLN dla PL). */
    val price: Double,
    val currency: String,
    /** Standardowy koszt dostawy w walucie źródłowej (0.0 = darmowa). */
    val shipping: Double,
    val availability: Availability,
    val availabilityText: String?,
    /** "new" – inne wartości są odrzucane. */
    val condition: String,
    val simFree: Boolean,
    val contract: Boolean,
    val url: String,
    /** Moment weryfikacji ceny u źródła (epoch ms, UTC). */
    val checkedAt: Long,
    /** Skąd pochodzi cena, np. "awin-feed", "amazon-creators-api", "structured-data". */
    val source: String,
) {
    val shopKey: String get() = shopKey(market, shop)
}

fun shopKey(market: Market, shop: String): String = market.code + ":" + shop.trim().lowercase()

enum class SourceState(val code: String) {
    OK("ok"), NO_MATCH("no_match"), ERROR("error"), DISABLED("disabled"),

    /** Sklep sam odmawia automatom (HTTP 401/403/429 albo zakaz w robots.txt) – to nie awaria, tylko jego decyzja. */
    BLOCKED("blocked");

    /** Tym razem bez ceny ze sklepu – zostaje ostatnia poprawna (maks. 72 h). */
    val failed: Boolean get() = this == ERROR || this == BLOCKED

    companion object {
        fun fromCode(code: String?): SourceState =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: ERROR
    }
}

/** Status jednego źródła (sklepu) w ostatnim przebiegu serwera. */
data class SourceStatus(
    val shop: String,
    val market: Market,
    val state: SourceState,
    val method: String?,
    val message: String?,
    val checkedAt: Long?,
    val offerCount: Int,
) {
    val shopKey: String get() = shopKey(market, shop)
}

/** Kurs GBP/PLN (ile złotych za 1 funta). */
data class FxRate(
    val gbpPln: Double,
    /** "NBP" albo "ECB". */
    val source: String,
    /** Numer tabeli NBP (np. "244/A/NBP/2026") – dla ECB null. */
    val table: String?,
    /** Data obowiązywania kursu, ISO yyyy-MM-dd. */
    val effectiveDate: String,
    val fetchedAt: Long,
)

/** Wpis historii – zapisywany tylko przy zmianie najniższej ceny lub sklepu. */
data class HistoryEntry(
    val market: Market,
    val at: Long,
    val pricePln: Double,
    val sourcePrice: Double,
    val currency: String,
    val shop: String,
)

/** Dane jednego wariantu (256 GB / 512 GB). */
data class ProductData(
    val offers: List<Offer> = emptyList(),
    val sources: List<SourceStatus> = emptyList(),
    val history: List<HistoryEntry> = emptyList(),
    val feedGeneratedAt: Long? = null,
    /** Problem z feedem tego wariantu w ostatniej próbie (null = feed pobrany i aktualny). */
    val feedError: String? = null,
    /** Ostrzeżenia z ostatniej próby (np. błąd pojedynczego sklepu). */
    val warnings: List<String> = emptyList(),
    /** Ostatnia lista sklepów do odczytu przez telefon (z feedu) – działa także, gdy serwer chwilowo milczy. */
    val deviceConfigJson: String? = null,
    /** Ostatni odczyt stron sklepów przez telefon. */
    val deviceLastRun: Long? = null,
    /** Punkty odniesienia powiadomień o promocjach (po jednym na rynek). */
    val alertBaselines: List<AlertBaseline> = emptyList(),
)

/** Cały zapisany stan aplikacji (DataStore przechowuje go jako JSON). */
data class AppState(
    /** Dane wariantów, klucz = [ProductSpec.id]. */
    val products: Map<String, ProductData> = emptyMap(),
    val fx: FxRate? = null,
    /** Ostatnia POPRAWNA aktualizacja głównego wariantu (widżet): feed pobrany i świeży, kurs dostępny. */
    val lastSuccessAt: Long? = null,
    /** Ostatnia próba (udana lub nie). */
    val lastAttemptAt: Long? = null,
    /** Błąd ostatniej próby dla głównego wariantu lub kursu – null, jeżeli się powiodła. */
    val lastError: String? = null,
    /** Ostrzeżenia wspólne (np. kurs z ECB zamiast NBP). */
    val warnings: List<String> = emptyList(),
    /** Ustawiane na czas odświeżania; przeterminowuje się samo, gdyby proces zginął. */
    val refreshingSince: Long? = null,
) {
    fun product(id: String): ProductData = products[id] ?: ProductData()

    /** Wariant pokazywany w widżecie (256 GB). */
    val primary: ProductData get() = product(Products.PRIMARY.id)

    fun withProduct(id: String, data: ProductData): AppState = copy(products = products + (id to data))
}

/** Wynik parsowania feedu z serwera. */
data class ParsedFeed(
    val schema: Int,
    val product: String,
    val generatedAt: Long,
    val offers: List<Offer>,
    val sources: List<SourceStatus>,
    /** Oferty pominięte z powodu błędnego formatu – do diagnostyki. */
    val skipped: List<String>,
    /** Sekcja "device" (surowy JSON): sklepy, których strony może odczytać telefon – patrz [DeviceConfig]. */
    val deviceJson: String? = null,
)

enum class DealLevel(val labelPl: String) {
    NONE("cena standardowa"),
    GOOD("dobra oferta"),
    VERY_GOOD("bardzo dobra oferta"),
    EXCELLENT("doskonała oferta"),
}

enum class Trend { DOWN, UP, NONE }

enum class SyncIndicator { OK, WARNING, REFRESHING, NONE }

/** Najlepsza oferta rynku po przeliczeniu na PLN. */
data class BestPrice(val offer: Offer, val pricePln: Double, val level: DealLevel)
