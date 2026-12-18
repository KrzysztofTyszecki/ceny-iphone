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

    private const val VERSION = 1

    fun encode(s: AppState): String = buildJsonObject {
        put("v", VERSION)
        putJsonArray("offers") {
            s.offers.forEach { o ->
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
            s.sources.forEach { src ->
                addJsonObject {
                    put("shop", src.shop); put("market", src.market.code); put("status", src.state.code)
                    put("method", src.method); put("message", src.message)
                    put("checkedAt", src.checkedAt); put("offers", src.offerCount)
                }
            }
        }
        s.fx?.let { fx ->
            putJsonObject("fx") {
                put("gbpPln", fx.gbpPln); put("source", fx.source); put("table", fx.table)
                put("effectiveDate", fx.effectiveDate); put("fetchedAt", fx.fetchedAt)
            }
        }
        putJsonArray("history") {
            s.history.forEach { h ->
                addJsonObject {
                    put("market", h.market.code); put("at", h.at); put("pricePln", h.pricePln)
                    put("sourcePrice", h.sourcePrice); put("currency", h.currency); put("shop", h.shop)
                }
            }
        }
        put("feedGeneratedAt", s.feedGeneratedAt)
        put("lastSuccessAt", s.lastSuccessAt)
        put("lastAttemptAt", s.lastAttemptAt)
        put("lastError", s.lastError)
        putJsonArray("warnings") { s.warnings.forEach { add(JsonPrimitive(it)) } }
        put("refreshingSince", s.refreshingSince)
        put("deviceConfigJson", s.deviceConfigJson)
        put("deviceLastRun", s.deviceLastRun)
        putJsonArray("alertBaselines") {
            s.alertBaselines.forEach { b ->
                addJsonObject {
                    put("market", b.market.code); put("pricePln", b.pricePln); put("sourcePrice", b.sourcePrice)
                    put("level", b.level.name); put("at", b.at)
                }
            }
        }
    }.toString()

    fun decode(text: String?): AppState {
        if (text.isNullOrBlank()) return AppState()
        val root = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return AppState()
        return AppState(
            offers = root.arr("offers").mapNotNull { el -> (el as? JsonObject)?.let { runCatching { decodeOffer(it) }.getOrNull() } },
            sources = root.arr("sources").mapNotNull { el -> (el as? JsonObject)?.let { runCatching { decodeSource(it) }.getOrNull() } },
            fx = (root["fx"] as? JsonObject)?.let { o ->
                val rate = o.dbl("gbpPln"); val date = o.str("effectiveDate"); val at = o.long("fetchedAt")
                if (rate != null && date != null && at != null) FxRate(rate, o.str("source") ?: "?", o.str("table"), date, at) else null
            },
            history = root.arr("history").mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val m = Market.fromCode(o.str("market")) ?: return@mapNotNull null
                val at = o.long("at") ?: return@mapNotNull null
                val pln = o.dbl("pricePln") ?: return@mapNotNull null
                HistoryEntry(m, at, pln, o.dbl("sourcePrice") ?: pln, o.str("currency") ?: m.currency, o.str("shop") ?: "")
            },
            feedGeneratedAt = root.long("feedGeneratedAt"),
            lastSuccessAt = root.long("lastSuccessAt"),
            lastAttemptAt = root.long("lastAttemptAt"),
            lastError = root.str("lastError"),
            warnings = root.arr("warnings").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
            refreshingSince = root.long("refreshingSince"),
            deviceConfigJson = root.str("deviceConfigJson"),
            deviceLastRun = root.long("deviceLastRun"),
            alertBaselines = root.arr("alertBaselines").mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val m = Market.fromCode(o.str("market")) ?: return@mapNotNull null
                val pln = o.dbl("pricePln") ?: return@mapNotNull null
                val level = DealLevel.entries.firstOrNull { it.name == o.str("level") } ?: DealLevel.NONE
                AlertBaseline(m, pln, o.dbl("sourcePrice") ?: pln, level, o.long("at") ?: 0L)
            },
        )
    }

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
