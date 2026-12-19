package pl.cenyiphone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Metoda zapisywana w ofertach/statusach pobranych przez telefon. */
const val DEVICE_METHOD = "device-structured-data"

/** Oferta w postaci surowej – tak, jak opisała ją strona sklepu (przed walidacją). */
data class RawOffer(
    val title: String,
    val price: Double?,
    val currency: String?,
    val url: String,
    val shipping: Double? = null,
    val availability: Availability = Availability.UNKNOWN,
    val availabilityText: String? = null,
    /** "new" | "used" | "refurbished" | "other:…" | null (brak informacji) */
    val condition: String? = null,
    val seller: String? = null,
    val color: String? = null,
    val gtin: String? = null,
    /** AggregateOffer – zbiorcza cena wielu sprzedawców, nieweryfikowalna. */
    val aggregate: Boolean = false,
)

/** Reguły dopasowania produktu (z config.toml serwera). */
data class ProductRules(
    val requireAll: List<String>,
    val storageGb: Int,
    val colors: Map<String, List<String>>,
    val gtins: Set<String>,
)

/** Sklep, którego stronę produktu może odczytać telefon (gdy serwer jest blokowany). */
data class DeviceShop(
    val name: String,
    val market: Market,
    val urls: List<String>,
    val sellerAllow: List<String>,
    /** "reject" albo "assume_shop" */
    val sellerMissing: String,
    val simFreeByDefault: Boolean,
    val defaultShipping: Double,
    val assumeNewIfMissing: Boolean,
    val serverStatus: SourceState?,
) {
    val shopKey: String get() = shopKey(market, name)
}

data class DeviceConfig(val product: ProductRules, val shops: List<DeviceShop>) {
    companion object {
        /** Sekcja "device" z prices.json. Błędny fragment = brak konfiguracji (null), nigdy wyjątek. */
        fun parse(json: String?): DeviceConfig? {
            if (json.isNullOrBlank()) return null
            val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return null
            val p = root["product"] as? JsonObject ?: return null
            val requireAll = p.strings("requireAll").takeIf { it.isNotEmpty() } ?: return null
            val storage = p.int("storageGb") ?: return null
            val colors = (p["colors"] as? JsonObject)?.mapValues { (_, v) ->
                (v as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull } ?: emptyList()
            } ?: emptyMap()
            val product = ProductRules(requireAll, storage, colors, p.strings("gtins").toSet())
            val shops = (root["shops"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { el ->
                val s = el as? JsonObject ?: return@mapNotNull null
                val market = Market.fromCode(s.str("market")) ?: return@mapNotNull null
                val name = s.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val urls = s.strings("urls").filter { it.startsWith("https://") }
                if (urls.isEmpty()) return@mapNotNull null
                DeviceShop(
                    name = name,
                    market = market,
                    urls = urls,
                    sellerAllow = s.strings("sellerAllow").ifEmpty { listOf(name) },
                    sellerMissing = s.str("sellerMissing") ?: "reject",
                    simFreeByDefault = s.bool("simFreeByDefault") ?: false,
                    defaultShipping = s.dbl("defaultShipping") ?: 0.0,
                    assumeNewIfMissing = s.bool("assumeNewIfMissing") ?: true,
                    serverStatus = s.str("serverStatus")?.let { SourceState.fromCode(it) },
                )
            }
            return DeviceConfig(product, shops)
        }

        private fun JsonObject.strings(key: String): List<String> =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() } ?: emptyList()
    }
}

/** Wynik odczytu stron przez telefon w jednym przebiegu. */
data class DeviceBatch(
    val offers: List<Offer>,
    val sources: List<SourceStatus>,
    val ranAt: Long,
    /** Sklepy, których telefon nie sprawdził, bo nie miał internetu (klucz [shopKey] → powód) – to nie są błędy sklepu. */
    val notChecked: Map<String, String> = emptyMap(),
)
