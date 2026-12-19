package pl.cenyiphone.core

import java.text.Normalizer
import java.util.Locale

/**
 * Te same reguły co backend/pricefeed/matching.py: ten sam produkt, nowy, SIM-free, bez umowy,
 * sprzedawca = sam sklep. Używane, gdy telefon sam odczytuje stronę produktu.
 */
object Matching {

    private val EXCLUDE: List<Regex> = listOf(
        """refurb""", """renewed""", """recondition""", """pre[ -]?owned""", """\bused\b""", """second hand""",
        """odnowion""", """uzywan""", """powystaw""", """\boutlet\b""", """\bgrade [abc]\b""", """\bklasa [abc]\b""",
        """open box""", """otwarte opakowanie""", """\bdemo\b""", """ekspozycyj""",
        """\bcontract\b""", """pay monthly""", """\bumow""", """abonament""", """\bplan\b""",
        """network locked""", """\blocked\b""", """simlock""", """sim lock""",
        """\bcase\b""", """\betui\b""", """\bcover\b""", """screen protector""", """tempered glass""", """\bszklo\b""", """\bfolia\b""",
        """charger""", """ladowark""", """\bcable\b""", """\bkabel\b""", """\bfor iphone\b""", """\bdo iphone""", """compatible""", """kompatybil""",
        """\bduo\b""", """\bair\b""",
    ).map { Regex(it) }
    /** Pojemności iPhone'ów w GB – każda poza monitorowaną oznacza inny wariant (do tego 1 TB / 2 TB). */
    private val STORAGE_GB = listOf(64, 128, 256, 512)
    private val otherStorageCache = HashMap<Int, Regex>()
    private fun otherStorage(target: Int): Regex = synchronized(otherStorageCache) {
        otherStorageCache.getOrPut(target) {
            val others = STORAGE_GB.filter { it != target }.joinToString("|")
            Regex("""\b($others)\s*(gb|go)\b|\b[12]\s*tb\b""")
        }
    }
    private val SIM_FREE = Regex("""sim[ -]?free|unlocked|bez simlock|odblokowan""")
    private val PUNCT = Regex("""[-_/|,;:()\[\]"'’+®™]""")
    private val SPACES = Regex("""[\u00a0\u2009\u202f\s]+""")
    private val MARKS = Regex("""\p{Mn}+""")

    private val AVAILABILITY: Map<String, Availability> = mapOf(
        "instock" to Availability.IN_STOCK, "onlineonly" to Availability.IN_STOCK, "in_stock" to Availability.IN_STOCK,
        "in stock" to Availability.IN_STOCK, "available" to Availability.IN_STOCK, "dostepny" to Availability.IN_STOCK,
        "instoreonly" to Availability.LIMITED, "limitedavailability" to Availability.LIMITED, "backorder" to Availability.LIMITED,
        "madetoorder" to Availability.LIMITED, "in_stock_scarce" to Availability.LIMITED, "leadtime" to Availability.LIMITED,
        "preorder" to Availability.PREORDER, "presale" to Availability.PREORDER, "pre order" to Availability.PREORDER,
        "przedsprzedaz" to Availability.PREORDER,
        "outofstock" to Availability.OUT_OF_STOCK, "soldout" to Availability.OUT_OF_STOCK, "discontinued" to Availability.OUT_OF_STOCK,
        "out_of_stock" to Availability.OUT_OF_STOCK, "out of stock" to Availability.OUT_OF_STOCK, "niedostepny" to Availability.OUT_OF_STOCK,
    )

    private val CONDITION: Map<String, String> = mapOf(
        "new" to "new", "newcondition" to "new", "nowy" to "new", "brand new" to "new",
        "used" to "used", "usedcondition" to "used", "uzywany" to "used", "damagedcondition" to "used",
        "refurbished" to "refurbished", "refurbishedcondition" to "refurbished", "renewed" to "refurbished", "odnowiony" to "refurbished",
    )

    fun normalize(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var t = text.replace('ł', 'l').replace('Ł', 'L')
        t = MARKS.replace(Normalizer.normalize(t, Normalizer.Form.NFKD), "").lowercase(Locale.ROOT)
        t = PUNCT.replace(t, " ")
        return SPACES.replace(t, " ").trim()
    }

    fun availability(value: String?): Availability {
        if (value.isNullOrBlank()) return Availability.UNKNOWN
        val v = value.trim().substringAfterLast('/')
        val n = normalize(v)
        for (key in listOf(v.lowercase(Locale.ROOT), n, n.replace(" ", ""), v.lowercase(Locale.ROOT).replace(" ", ""))) {
            AVAILABILITY[key]?.let { return it }
        }
        return Availability.UNKNOWN
    }

    fun condition(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val v = value.trim().substringAfterLast('/')
        return CONDITION[v.lowercase(Locale.ROOT)] ?: CONDITION[normalize(v)] ?: ("other:" + v.lowercase(Locale.ROOT).take(30))
    }

    /** "1,299.00" / "6 799,00 zł" / "1.299,00" / "1299.00 GBP" → Double */
    fun parsePrice(value: String?): Double? {
        if (value.isNullOrBlank()) return null
        var s = value.replace("\u00a0", "").replace(" ", "").filter { it.isDigit() || it == ',' || it == '.' || it == '-' }
        if (s.isEmpty()) return null
        if (',' in s && '.' in s) {
            s = if (s.lastIndexOf(',') > s.lastIndexOf('.')) s.replace(".", "").replace(',', '.') else s.replace(",", "")
        } else if (',' in s) {
            val tail = s.substringAfterLast(',')
            s = if (tail.length in 1..2) s.substringBeforeLast(',').replace(",", "") + "." + tail else s.replace(",", "")
        }
        return s.toDoubleOrNull()
    }

    fun detectColor(text: String, colors: Map<String, List<String>>): String? {
        val n = normalize(text)
        for ((canonical, aliases) in colors) {
            for (alias in listOf(canonical) + aliases) {
                val a = normalize(alias)
                if (a.isNotEmpty() && Regex("""\b""" + Regex.escape(a) + """\b""").containsMatchIn(n)) return canonical
            }
        }
        return null
    }

    /** null = dokładnie monitorowany produkt; inaczej powód odrzucenia. */
    fun productMismatch(raw: RawOffer, rules: ProductRules): String? {
        val title = normalize(raw.title)
        val gtinMatch = raw.gtin != null && raw.gtin.trim() in rules.gtins
        if (!gtinMatch) {
            val missing = rules.requireAll.filter { normalize(it) !in title }
            if (missing.isNotEmpty()) return "inny produkt (brak: ${missing.joinToString()})"
            val where = title + " " + normalize(raw.url)
            if (!Regex("""\b${rules.storageGb}\s*(gb|go|g|b)\b""").containsMatchIn(where)) {
                return "brak pojemności ${rules.storageGb} GB w nazwie/adresie"
            }
            if (otherStorage(rules.storageGb).containsMatchIn(where)) return "inna pojemność"
        }
        EXCLUDE.firstOrNull { it.containsMatchIn(title) }?.let { return "wykluczone słowo: " + it.pattern.replace("\\b", "") }
        return null
    }

    private fun sellerCheck(raw: RawOffer, shop: DeviceShop): Triple<String, Boolean, String?> {
        val allow = shop.sellerAllow.map { normalize(it) }
        val seller = raw.seller?.trim()
        if (!seller.isNullOrEmpty()) {
            val s = normalize(seller)
            val ok = allow.any { s == it || s.startsWith("$it ") }
            return Triple(seller, ok, if (ok) null else "sprzedawca spoza listy: $seller")
        }
        if (raw.aggregate) return Triple("", false, "oferta zbiorcza (AggregateOffer) – nieznany sprzedawca")
        return if (shop.sellerMissing == "assume_shop") Triple(shop.name, true, null)
        else Triple("", false, "brak informacji o sprzedawcy")
    }

    /** → (oferta, null) albo (null, powód odrzucenia). */
    fun evaluate(raw: RawOffer, shop: DeviceShop, rules: ProductRules, now: Long): Pair<Offer?, String?> {
        val expected = shop.market.currency
        val currency = raw.currency?.uppercase(Locale.ROOT) ?: ""
        if (currency != expected) return null to "waluta ${currency.ifEmpty { "?" }} zamiast $expected"
        val price = raw.price ?: return null to "brak ceny"
        val range = Rules.SANE_PRICE_RANGE.getValue(currency)
        if (price !in range) return null to "cena poza zakresem sensowności"
        productMismatch(raw, rules)?.let { return null to it }
        if (raw.condition == null && !shop.assumeNewIfMissing) return null to "brak informacji o stanie"
        if (raw.condition != null && raw.condition != "new") return null to "stan: ${raw.condition}"
        if (!raw.url.startsWith("https://")) return null to "brak linku https"
        val (seller, verified, reason) = sellerCheck(raw, shop)
        if (reason != null) return null to reason
        val simFree = shop.simFreeByDefault || SIM_FREE.containsMatchIn(normalize(raw.title))
        if (!simFree) return null to "brak potwierdzenia SIM-free"
        val shipping = raw.shipping ?: shop.defaultShipping
        if (shipping < 0.0 || shipping > 100.0) return null to "nietypowy koszt dostawy"
        return Offer(
            market = shop.market,
            shop = shop.name,
            seller = seller,
            sellerVerified = verified,
            title = raw.title.trim().take(200),
            color = raw.color ?: detectColor(raw.title, rules.colors),
            price = price,
            currency = currency,
            shipping = shipping,
            availability = raw.availability,
            availabilityText = raw.availabilityText,
            condition = "new",
            simFree = true,
            contract = false,
            url = raw.url,
            checkedAt = now,
            source = DEVICE_METHOD,
        ) to null
    }

    data class Evaluated(val offers: List<Offer>, val rejected: Map<String, Int>)

    /** Walidacja + usunięcie tej samej oferty opisanej na kilku stronach (preferowany link do karty danego koloru). */
    fun evaluateAll(raws: List<RawOffer>, shop: DeviceShop, rules: ProductRules, now: Long): Evaluated {
        val rejected = LinkedHashMap<String, Int>()
        val unique = LinkedHashMap<Triple<String, Double, Availability>, Offer>()
        for (raw in raws) {
            val (offer, reason) = evaluate(raw, shop, rules, now)
            if (offer == null) {
                val r = reason ?: "?"
                rejected[r] = (rejected[r] ?: 0) + 1
                continue
            }
            val key = Triple(normalize(offer.color ?: offer.title), PriceLogic.round2(offer.price), offer.availability)
            val prev = unique[key]
            if (prev == null || (urlMatchesColor(offer, rules) && !urlMatchesColor(prev, rules))) unique[key] = offer
        }
        return Evaluated(unique.values.toList(), rejected)
    }

    private fun urlMatchesColor(o: Offer, rules: ProductRules): Boolean {
        val color = o.color ?: return false
        val url = normalize(o.url)
        val canonical = rules.colors.keys.firstOrNull { it.equals(color, true) || rules.colors[it].orEmpty().any { a -> a.equals(color, true) } }
        val names = listOf(color) + (canonical?.let { listOf(it) + rules.colors[it].orEmpty() } ?: emptyList())
        return names.any { normalize(it).isNotEmpty() && normalize(it) in url }
    }
}
