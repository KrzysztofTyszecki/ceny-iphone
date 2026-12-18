package pl.cenyiphone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.time.Instant
import java.time.OffsetDateTime

class FeedFormatException(message: String) : Exception(message)

/**
 * Parser feedu `prices.json` (schemat 1) generowanego przez serwer agregujący (katalog backend/).
 * Parsowanie jest celowo „ręczne" (drzewo JSON) – każda oferta jest walidowana osobno,
 * a uszkodzona oferta jest pomijana zamiast psuć cały feed.
 */
object FeedParser {

    private val json = Json { isLenient = false }

    fun parse(text: String): ParsedFeed {
        val root = runCatching { json.parseToJsonElement(text) }.getOrElse {
            throw FeedFormatException("feed nie jest poprawnym JSON-em")
        } as? JsonObject ?: throw FeedFormatException("feed nie jest obiektem JSON")

        val schema = root.int("schema") ?: throw FeedFormatException("brak pola schema")
        if (schema != Rules.FEED_SCHEMA) throw FeedFormatException("nieobsługiwana wersja feedu: $schema")
        val product = root.str("product") ?: throw FeedFormatException("brak pola product")
        val generatedAt = root.str("generatedAt")?.let(::parseInstant)
            ?: throw FeedFormatException("brak lub błędne pole generatedAt")

        val skipped = mutableListOf<String>()
        val offers = (root["offers"] as? JsonArray ?: JsonArray(emptyList())).mapIndexedNotNull { i, el ->
            try {
                parseOffer(el as? JsonObject ?: throw FeedFormatException("nie jest obiektem"))
            } catch (e: FeedFormatException) {
                skipped += "oferta #$i: ${e.message}"
                null
            }
        }
        val sources = (root["sources"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { el ->
            (el as? JsonObject)?.let { runCatching { parseSource(it) }.getOrNull() }
        }
        val device = (root["device"] as? JsonObject)?.toString()
        return ParsedFeed(schema, product, generatedAt, offers, sources, skipped, device)
    }

    private fun parseOffer(o: JsonObject): Offer {
        val market = Market.fromCode(o.str("market")) ?: throw FeedFormatException("nieznany rynek")
        val price = o.dbl("price") ?: throw FeedFormatException("brak ceny")
        val currency = o.str("currency")?.uppercase() ?: throw FeedFormatException("brak waluty")
        val url = o.str("url") ?: throw FeedFormatException("brak linku")
        val checkedAt = o.str("checkedAt")?.let(::parseInstant) ?: throw FeedFormatException("brak checkedAt")
        val shop = o.str("shop")?.takeIf { it.isNotBlank() } ?: throw FeedFormatException("brak sklepu")
        return Offer(
            market = market,
            shop = shop,
            seller = o.str("seller") ?: "",
            // brak informacji = NIE zweryfikowany
            sellerVerified = o.bool("sellerVerified") ?: false,
            title = o.str("title") ?: "",
            color = o.str("color")?.takeIf { it.isNotBlank() },
            price = price,
            currency = currency,
            shipping = o.dbl("shipping") ?: 0.0,
            availability = Availability.fromCode(o.str("availability")),
            availabilityText = o.str("availabilityText"),
            condition = o.str("condition") ?: "unknown",
            simFree = o.bool("simFree") ?: false,
            contract = o.bool("contract") ?: true,
            url = url,
            checkedAt = checkedAt,
            source = o.str("source") ?: "unknown",
        )
    }

    private fun parseSource(o: JsonObject): SourceStatus? {
        val market = Market.fromCode(o.str("market")) ?: return null
        val shop = o.str("shop") ?: return null
        return SourceStatus(
            shop = shop,
            market = market,
            state = SourceState.fromCode(o.str("status")),
            method = o.str("method"),
            message = o.str("message"),
            checkedAt = o.str("checkedAt")?.let(::parseInstant),
            offerCount = o.int("offers") ?: 0,
        )
    }

    fun parseInstant(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
        .recoverCatching { Instant.parse(s).toEpochMilli() }
        .getOrNull()
}

// --- pomocnicze akcesory drzewa JSON (wspólne z innymi parserami) ---

internal fun JsonObject.prim(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeUnless { it is JsonNull }
internal fun JsonObject.str(key: String): String? = prim(key)?.contentOrNull?.trim()
internal fun JsonObject.dbl(key: String): Double? = prim(key)?.doubleOrNull?.takeUnless { it.isNaN() || it.isInfinite() }
internal fun JsonObject.int(key: String): Int? = prim(key)?.intOrNull
internal fun JsonObject.bool(key: String): Boolean? = prim(key)?.booleanOrNull
internal fun JsonElement?.obj(): JsonObject? = this as? JsonObject
