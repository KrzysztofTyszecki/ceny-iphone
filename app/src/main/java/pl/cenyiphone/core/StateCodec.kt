package pl.cenyiphone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** Serializacja [AppState] do JSON-a przechowywanego w DataStore. Odporna na uszkodzone dane. */
object StateCodec {

    private const val VERSION = 2

    fun encode(s: AppState): String = buildJsonObject {
        put("v", VERSION)
        putJsonObject("products") {
            s.products.forEach { (id, p) -> put(id, encodeProduct(p)) }
        }
        s.fx?.let { fx ->
            putJsonObject("fx") {
                put("gbpPln", fx.gbpPln); put("source", fx.source); put("table", fx.table)
                put("effectiveDate", fx.effectiveDate); put("fetchedAt", fx.fetchedAt)
            }
        }
        put("lastSuccessAt", s.lastSuccessAt)
        put("lastAttemptAt", s.lastAttemptAt)
        put("lastError", s.lastError)
        putJsonArray("warnings") { s.warnings.forEach { add(JsonPrimitive(it)) } }
        put("refreshingSince", s.refreshingSince)
    }.toString()

    private fun encodeProduct(p: ProductData): JsonObject = buildJsonObject {
        putJsonArray("offers") {
            p.offers.forEach { o ->
                addJsonObject {
                    put("market", o.market.code); put("shop", o.shop); put("seller", o.seller)
                    put("sellerVerified", o.sellerVerified); put("title", o.title); put("color", o.color)
                    put("price", o.price); put("currency", o.currency); put("shipping", o.shipping)
                    put("availability", o.availability.code); put("availabilityText", o.availabilityText)
                    put("condition", o.condition); put("simFree", o.simFree); put("contract", o.contract)
                    put("url", o.url); put("checkedAt", o.checkedAt); put("source", o.source)
                }
            }
        }
        putJsonArray("sources") {
            p.sources.forEach { src ->
                addJsonObject {
                    put("shop", src.shop); put("market", src.market.code); put("status", src.state.code)
                    put("method", src.method); put("message", src.message)
                    put("checkedAt", src.checkedAt); put("offers", src.offerCount)
                }
            }
        }
        putJsonArray("history") {
            p.history.forEach { h ->
                addJsonObject {
                    put("market", h.market.code); put("at", h.at); put("pricePln", h.pricePln)
                    put("sourcePrice", h.sourcePrice); put("currency", h.currency); put("shop", h.shop)
                }
            }
        }
        put("feedGeneratedAt", p.feedGeneratedAt)
        put("feedError", p.feedError)
        putJsonArray("warnings") { p.warnings.forEach { add(JsonPrimitive(it)) } }
        put("deviceConfigJson", p.deviceConfigJson)
        put("deviceLastRun", p.deviceLastRun)
        putJsonArray("alertBaselines") {
            p.alertBaselines.forEach { b ->
                addJsonObject {
                    put("market", b.market.code); put("pricePln", b.pricePln); put("sourcePrice", b.sourcePrice)
                    put("level", b.level.name); put("at", b.at)
                }
            }
        }
    }

    fun decode(text: String?): AppState {
        if (text.isNullOrBlank()) return AppState()
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return AppState()
        val products: Map<String, ProductData> = when (val obj = root["products"]) {
            is JsonObject -> obj.mapNotNull { (id, el) -> (el as? JsonObject)?.let { id to decodeProduct(it) } }.toMap()
            // wersja 1: jeden produkt zapisany w korzeniu – przenosimy go do głównego wariantu (256 GB)
            else -> mapOf(Products.PRIMARY.id to decodeProduct(root))
        }
        return AppState(
            products = products,
            fx = (root["fx"] as? JsonObject)?.let { o ->
                val rate = o.dbl("gbpPln"); val date = o.str("effectiveDate"); val at = o.long("fetchedAt")
                if (rate != null && date != null && at != null) FxRate(rate, o.str("source") ?: "?", o.str("table"), date, at) else null
            },
            lastSuccessAt = root.long("lastSuccessAt"),
            lastAttemptAt = root.long("lastAttemptAt"),
            lastError = root.str("lastError"),
            warnings = if (root["products"] is JsonObject) root.arr("warnings").mapNotNull { (it as? JsonPrimitive)?.contentOrNull } else emptyList(),
            refreshingSince = root.long("refreshingSince"),
        )
    }

    private fun decodeProduct(o: JsonObject): ProductData = ProductData(
        offers = o.arr("offers").mapNotNull { el -> (el as? JsonObject)?.let { runCatching { decodeOffer(it) }.getOrNull() } },
        sources = o.arr("sources").mapNotNull { el -> (el as? JsonObject)?.let { runCatching { decodeSource(it) }.getOrNull() } },
        history = o.arr("history").mapNotNull { el ->
            val h = el as? JsonObject ?: return@mapNotNull null
            val m = Market.fromCode(h.str("market")) ?: return@mapNotNull null
            val at = h.long("at") ?: return@mapNotNull null
            val pln = h.dbl("pricePln") ?: return@mapNotNull null
            HistoryEntry(m, at, pln, h.dbl("sourcePrice") ?: pln, h.str("currency") ?: m.currency, h.str("shop") ?: "")
        },
        feedGeneratedAt = o.long("feedGeneratedAt"),
        feedError = o.str("feedError"),
        warnings = o.arr("warnings").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
        deviceConfigJson = o.str("deviceConfigJson"),
        deviceLastRun = o.long("deviceLastRun"),
        alertBaselines = o.arr("alertBaselines").mapNotNull { el ->
            val b = el as? JsonObject ?: return@mapNotNull null
            val m = Market.fromCode(b.str("market")) ?: return@mapNotNull null
            val pln = b.dbl("pricePln") ?: return@mapNotNull null
            val level = DealLevel.entries.firstOrNull { it.name == b.str("level") } ?: DealLevel.NONE
            AlertBaseline(m, pln, b.dbl("sourcePrice") ?: pln, level, b.long("at") ?: 0L)
        },
    )

    private fun decodeOffer(o: JsonObject): Offer = Offer(
        market = Market.fromCode(o.str("market"))!!,
        shop = o.str("shop")!!,
        seller = o.str("seller") ?: "",
        sellerVerified = o.bool("sellerVerified") ?: false,
        title = o.str("title") ?: "",
        color = o.str("color"),
        price = o.dbl("price")!!,
        currency = o.str("currency")!!,
        shipping = o.dbl("shipping") ?: 0.0,
        availability = Availability.fromCode(o.str("availability")),
        availabilityText = o.str("availabilityText"),
        condition = o.str("condition") ?: "unknown",
        simFree = o.bool("simFree") ?: false,
        contract = o.bool("contract") ?: true,
        url = o.str("url")!!,
        checkedAt = o.long("checkedAt")!!,
        source = o.str("source") ?: "unknown",
    )

    private fun decodeSource(o: JsonObject): SourceStatus = SourceStatus(
        shop = o.str("shop")!!,
        market = Market.fromCode(o.str("market"))!!,
        state = SourceState.fromCode(o.str("status")),
        method = o.str("method"),
        message = o.str("message"),
        checkedAt = o.long("checkedAt"),
        offerCount = o.int("offers") ?: 0,
    )

    private fun JsonObject.arr(key: String): JsonArray = this[key] as? JsonArray ?: JsonArray(emptyList())
    private fun JsonObject.long(key: String): Long? = prim(key)?.longOrNull
}
