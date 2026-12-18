package pl.cenyiphone.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Dane schema.org ze strony produktu (JSON-LD, a zapasowo meta „product:price" / microdata) –
 * odpowiednik backend/pricefeed/adapters/structured_data.py. To nie jest oficjalne API:
 * strona może zmienić markup albo zablokować automat; wtedy wynik jest pusty.
 */
object StructuredData {

    private val json = Json { isLenient = true }
    private val LD_JSON = Regex("""<script\b[^>]*application/ld\+json[^>]*>(.*?)</script\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val SCRIPT_STYLE = Regex("""<(script|style|noscript)\b.*?</\1\s*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val TAG = Regex("""<[^>]+>""")
    private val OPEN_TAG = Regex("""<([a-zA-Z][a-zA-Z0-9]*)\b([^>]*)>""")
    private val ATTR = Regex("""([a-zA-Z_:][-a-zA-Z0-9_:.]*)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
    private val PRODUCT_TYPES = setOf("Product", "IndividualProduct", "ProductModel")

    /** Teksty, po których sklepy podają sprzedawcę marketplace, gdy JSON-LD go nie zawiera. */
    private val SELLER_MARKERS = listOf(
        "Sprzedaż i wysyłka przez", "Sprzedaje i wysyła", "Sprzedawca:",
        "Sold and (?:shipped|dispatched|fulfilled) by", "Sold by",
    )

    fun parse(html: String, pageUrl: String): List<RawOffer> {
        var offers = fromJsonLd(LD_JSON.findAll(html).map { it.groupValues[1] }.toList(), pageUrl)
        if (offers.isEmpty()) offers = fromMeta(html, pageUrl)
        if (offers.isNotEmpty() && offers.all { it.seller.isNullOrBlank() }) {
            sellerFromText(pageText(html))?.let { seller ->
                offers = offers.map { if (it.aggregate) it else it.copy(seller = seller) }
            }
        }
        return offers
    }

    // ---------------------------------------------------------------- JSON-LD

    fun fromJsonLd(blocks: List<String>, pageUrl: String): List<RawOffer> {
        val out = mutableListOf<RawOffer>()
        for (block in blocks) {
            val root = runCatching { json.parseToJsonElement(block.trim()) }.getOrNull() ?: continue
            for (node in walk(root)) {
                if (types(node).none { it in PRODUCT_TYPES }) continue
                val title = node.text("name") ?: ""
                val color = node.text("color")
                val gtin = listOf("gtin13", "gtin", "gtin12", "gtin14", "ean").firstNotNullOfOrNull { node.text(it) }
                for (off in asObjects(node["offers"])) {
                    val nested = asObjects(off["offers"])
                    val candidates = if ("AggregateOffer" in types(off) && nested.isNotEmpty()) nested else listOf(off)
                    for (o in candidates) {
                        val aggregate = "AggregateOffer" in types(o)
                        val spec = asObjects(o["priceSpecification"]).firstOrNull()
                        val price = Matching.parsePrice(o.text("price"))
                            ?: Matching.parsePrice(spec?.text("price"))
                            ?: if (aggregate) Matching.parsePrice(o.text("lowPrice")) else null
                        val currency = o.text("priceCurrency") ?: spec?.text("priceCurrency")
                        val url = o.text("url")?.takeIf { it.startsWith("https://") } ?: pageUrl
                        out += RawOffer(
                            title = title,
                            price = price,
                            currency = currency?.uppercase(),
                            url = url,
                            shipping = shipping(o),
                            availability = Matching.availability(o.text("availability")),
                            condition = Matching.condition(o.text("itemCondition") ?: node.text("itemCondition")),
                            seller = name(o["seller"]),
                            color = color,
                            gtin = gtin,
                            aggregate = aggregate,
                        )
                    }
                }
            }
        }
        return out
    }

    private fun walk(el: JsonElement): Sequence<JsonObject> = sequence {
        when (el) {
            is JsonObject -> {
                yield(el)
                for (v in el.values) yieldAll(walk(v))
            }
            is JsonArray -> for (v in el) yieldAll(walk(v))
            else -> Unit
        }
    }

    private fun types(o: JsonObject): Set<String> = when (val t = o["@type"]) {
        is JsonArray -> t.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        is JsonPrimitive -> setOfNotNull(t.contentOrNull)
        else -> emptySet()
    }

    private fun asObjects(el: JsonElement?): List<JsonObject> = when (el) {
        is JsonObject -> listOf(el)
        is JsonArray -> el.filterIsInstance<JsonObject>()
        else -> emptyList()
    }

    private fun JsonObject.text(key: String): String? = when (val v = this[key]) {
        is JsonPrimitive -> if (v is JsonNull) null else v.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }

    private fun name(el: JsonElement?): String? = when (el) {
        is JsonObject -> el.text("name") ?: el.text("legalName")
        is JsonArray -> asObjects(el).firstNotNullOfOrNull { it.text("name") }
        is JsonPrimitive -> if (el is JsonNull) null else el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        else -> null
    }

    private fun shipping(o: JsonObject): Double? = asObjects(o["shippingDetails"]).firstNotNullOfOrNull { sd ->
        asObjects(sd["shippingRate"]).firstNotNullOfOrNull { Matching.parsePrice(it.text("value")) }
    }

    // ---------------------------------------------------------------- meta / microdata

    fun fromMeta(html: String, pageUrl: String): List<RawOffer> {
        val meta = HashMap<String, String>()
        val props = HashMap<String, String>()
        for (m in OPEN_TAG.findAll(html)) {
            val tag = m.groupValues[1].lowercase()
            val attrs = ATTR.findAll(m.groupValues[2]).associate { a ->
                a.groupValues[1].lowercase() to (a.groupValues[2].ifEmpty { a.groupValues[3].ifEmpty { a.groupValues[4] } })
            }
            if (tag == "meta") {
                val key = (attrs["property"] ?: attrs["name"] ?: attrs["itemprop"])?.lowercase()
                val content = attrs["content"]
                if (key != null && content != null) meta.putIfAbsent(key, content)
            }
            val prop = attrs["itemprop"] ?: continue
            val value = attrs["content"] ?: attrs["href"] ?: attrs["value"]
                ?: html.substring(m.range.last + 1).substringBefore('<').trim().takeIf { it.isNotEmpty() }
            if (value != null) props.putIfAbsent(prop, decodeEntities(value))
        }
        val price = Matching.parsePrice(props["price"] ?: meta["product:price:amount"] ?: meta["og:price:amount"]) ?: return emptyList()
        val currency = props["priceCurrency"] ?: meta["product:price:currency"] ?: meta["og:price:currency"]
        return listOf(
            RawOffer(
                title = props["name"] ?: meta["og:title"]?.let(::decodeEntities) ?: "",
                price = price,
                currency = currency?.uppercase(),
                url = pageUrl,
                availability = Matching.availability(props["availability"] ?: meta["product:availability"]),
                condition = Matching.condition(props["itemCondition"] ?: meta["product:condition"]),
            )
        )
    }

    // ---------------------------------------------------------------- sprzedawca z tekstu strony

    fun pageText(html: String): String =
        decodeEntities(TAG.replace(SCRIPT_STYLE.replace(html, " "), "  "))

    fun sellerFromText(text: String): String? {
        for (marker in SELLER_MARKERS) {
            val re = Regex(
                marker + """\s*:?\s*([A-ZĄĆĘŁŃÓŚŹŻa-ząćęłńóśźż0-9][\w .&'’,ĄĆĘŁŃÓŚŹŻąćęłńóśźż-]{1,60}?)(?=\s{2,}|\s*[|•·\n]|$|\s+(?:Dostaw|Deliver|Zwrot|Return|Porównaj|Compare))""",
            )
            re.find(text)?.let { return it.groupValues[1].trim(' ', '.', ',', '-') }
        }
        return null
    }

    private fun decodeEntities(s: String): String = s
        .replace("&nbsp;", " ").replace("&#160;", " ").replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">")
}
