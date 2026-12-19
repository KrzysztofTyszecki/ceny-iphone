"""Reguły dopasowania produktu i weryfikacji oferty (nowy, SIM-free, bez umowy, wiarygodny sprzedawca)."""
from __future__ import annotations

import re
import unicodedata
from datetime import datetime, timedelta

from .model import Offer, RawOffer

# Rozsądne zakresy cen – odrzucają akcesoria, raty miesięczne i błędy feedów.
SANE_RANGE = {"GBP": (700.0, 2500.0), "PLN": (3500.0, 12000.0)}
MARKET_CURRENCY = {"UK": "GBP", "PL": "PLN"}

# Słowa wykluczające (po normalizacji: małe litery, bez polskich znaków).
EXCLUDE_PATTERNS = [
    r"refurb", r"renewed", r"recondition", r"pre[ -]?owned", r"\bused\b", r"second hand",
    r"odnowion", r"uzywan", r"powystaw", r"\boutlet\b", r"\bgrade [abc]\b", r"\bklasa [abc]\b",
    r"open box", r"otwarte opakowanie", r"\bdemo\b", r"ekspozycyj",
    r"\bcontract\b", r"pay monthly", r"\bumow", r"abonament", r"\bplan\b",
    r"network locked", r"\blocked\b", r"simlock", r"sim lock",
    r"\bcase\b", r"\betui\b", r"\bcover\b", r"screen protector", r"tempered glass", r"\bszklo\b", r"\bfolia\b",
    r"charger", r"ladowark", r"\bcable\b", r"\bkabel\b", r"\bfor iphone\b", r"\bdo iphone", r"compatible", r"kompatybil",
    r"\bduo\b", r"\bair\b",
]
# Pojemności iPhone'ów w GB – każda poza monitorowaną oznacza inny wariant (do tego 1 TB / 2 TB).
STORAGE_GB = (64, 128, 256, 512)


def other_storage(target: int) -> re.Pattern:
    others = "|".join(str(s) for s in STORAGE_GB if s != int(target))
    return re.compile(rf"\b({others})\s*(gb|go)\b|\b[12]\s*tb\b")


# zgodność wsteczna (wariant 256 GB)
OTHER_STORAGE = other_storage(256)
SIM_FREE_MARKERS = re.compile(r"sim[ -]?free|unlocked|bez simlock|odblokowan")

AVAILABILITY_MAP = {
    # schema.org
    "instock": "in_stock", "onlineonly": "in_stock", "instoreonly": "limited", "limitedavailability": "limited",
    "preorder": "preorder", "presale": "preorder", "backorder": "limited", "madetoorder": "limited",
    "outofstock": "out_of_stock", "soldout": "out_of_stock", "discontinued": "out_of_stock",
    # Google Merchant
    "in_stock": "in_stock", "out_of_stock": "out_of_stock",
    # Amazon OffersV2 availability.type
    "in_stock_scarce": "limited", "leadtime": "limited", "available_date": "limited",
    "unavailable": "out_of_stock",
    # inne
    "in stock": "in_stock", "out of stock": "out_of_stock", "pre-order": "preorder", "pre order": "preorder",
    "available": "in_stock", "dostepny": "in_stock", "niedostepny": "out_of_stock", "przedsprzedaz": "preorder",
}

CONDITION_MAP = {
    "new": "new", "newcondition": "new", "nowy": "new", "brand new": "new",
    "used": "used", "usedcondition": "used", "uzywany": "used",
    "refurbished": "refurbished", "refurbishedcondition": "refurbished", "renewed": "refurbished",
    "damagedcondition": "used", "odnowiony": "refurbished",
}


def normalize(text: str | None) -> str:
    if not text:
        return ""
    t = text.replace("ł", "l").replace("Ł", "L")
    t = unicodedata.normalize("NFKD", t)
    t = "".join(c for c in t if not unicodedata.combining(c)).lower()
    t = re.sub(r"[\u00a0\u2009\u202f]", " ", t)
    t = re.sub(r"[-_/|,;:()\[\]\"'’+®™]", " ", t)
    return re.sub(r"\s+", " ", t).strip()


def normalize_availability(value: str | None) -> str:
    if value is None:
        return "unknown"
    v = str(value).strip().rsplit("/", 1)[-1]  # https://schema.org/InStock → InStock
    for key in (v.lower(), normalize(v), normalize(v).replace(" ", ""), v.lower().replace(" ", "")):
        if key in AVAILABILITY_MAP:
            return AVAILABILITY_MAP[key]
    return "unknown"


def normalize_condition(value: str | None) -> str | None:
    if value is None or str(value).strip() == "":
        return None
    v = str(value).strip().rsplit("/", 1)[-1]
    return CONDITION_MAP.get(v.lower()) or CONDITION_MAP.get(normalize(v)) or "other:" + v.lower()[:30]


def parse_price(value) -> float | None:
    """'1,299.00' / '6 799,00 zł' / '1299.00 GBP' / 1299 → float."""
    if value is None:
        return None
    if isinstance(value, (int, float)):
        return float(value)
    s = str(value).strip()
    s = re.sub(r"[^\d,.\-]", "", s.replace("\u00a0", "").replace(" ", ""))
    if not s:
        return None
    if "," in s and "." in s:
        if s.rfind(",") > s.rfind("."):   # 1.299,00
            s = s.replace(".", "").replace(",", ".")
        else:                              # 1,299.00
            s = s.replace(",", "")
    elif "," in s:
        head, _, tail = s.rpartition(",")
        s = head.replace(",", "") + "." + tail if len(tail) in (1, 2) else s.replace(",", "")
    try:
        return float(s)
    except ValueError:
        return None


def detect_color(text: str, colors: dict[str, list[str]]) -> str | None:
    n = normalize(text)
    for canonical, aliases in colors.items():
        for alias in [canonical, *aliases]:
            if re.search(r"\b" + re.escape(normalize(alias)) + r"\b", n):
                return canonical
    return None


def product_mismatch(raw: RawOffer, product: dict) -> str | None:
    """None = to jest dokładnie monitorowany produkt; inaczej powód odrzucenia."""
    title = normalize(raw.title)
    if raw.gtin and raw.gtin.strip() in set(product.get("gtins", [])):
        title_ok = True
    else:
        missing = [p for p in product["require_all"] if normalize(p) not in title]
        if missing:
            return "inny produkt (brak: " + ", ".join(missing) + ")"
        storage = str(product["storage_gb"])
        # pojemność w nazwie albo w adresie (np. „…-256gb-czarny.html"); „256B" to spotykana literówka sklepów
        where = title + " " + normalize(raw.url)
        if not re.search(rf"\b{storage}\s*(gb|go|g|b)\b", where):
            return f"brak pojemności {storage} GB w nazwie/adresie"
        if other_storage(product["storage_gb"]).search(where):
            return "inna pojemność"
        title_ok = True
    for pat in EXCLUDE_PATTERNS:
        if re.search(pat, title):
            return "wykluczone słowo: " + re.sub(r"\\b", "", pat)
    return None if title_ok else "inny produkt"


def seller_check(raw: RawOffer, shop: dict) -> tuple[str, bool, str | None]:
    """→ (sprzedawca, zweryfikowany?, powód odrzucenia)."""
    allow = [normalize(a) for a in shop.get("seller_allow", [shop["name"]])]
    if raw.seller and raw.seller.strip():
        s = normalize(raw.seller)
        ok = any(s == a or s.startswith(a + " ") for a in allow)
        return raw.seller.strip(), ok, None if ok else f"sprzedawca spoza listy: {raw.seller.strip()}"
    if "aggregate_offer" in raw.flags:
        return "", False, "oferta zbiorcza (AggregateOffer) – nieznany sprzedawca"
    policy = shop.get("seller_missing", "reject")
    if policy == "assume_shop":
        return shop["name"], True, None
    return "", False, "brak informacji o sprzedawcy"


def evaluate(raw: RawOffer, shop: dict, product: dict, source: str, now: datetime, max_age_hours: float) -> tuple[Offer | None, str | None]:
    market = shop["market"]
    expected_currency = MARKET_CURRENCY[market]
    currency = (raw.currency or shop.get("currency") or "").upper()
    if currency != expected_currency:
        return None, f"waluta {currency or '?'} zamiast {expected_currency}"
    if raw.price is None:
        return None, "brak ceny"
    lo, hi = SANE_RANGE[currency]
    if not lo <= raw.price <= hi:
        return None, "cena poza zakresem sensowności"
    mismatch = product_mismatch(raw, product)
    if mismatch:
        return None, mismatch
    cond = raw.condition
    if cond is None and not shop.get("assume_new_if_missing", True):
        return None, "brak informacji o stanie"
    if cond not in (None, "new"):
        return None, f"stan: {cond}"
    if not raw.url.startswith("https://"):
        return None, "brak linku https"
    if raw.source_updated_at and now - raw.source_updated_at > timedelta(hours=max_age_hours):
        return None, "dane źródła nieaktualne"
    seller, verified, reason = seller_check(raw, shop)
    if reason:
        return None, reason
    sim_free = bool(shop.get("sim_free_by_default", False)) or bool(SIM_FREE_MARKERS.search(normalize(raw.title)))
    if not sim_free:
        return None, "brak potwierdzenia SIM-free"
    shipping = raw.shipping if raw.shipping is not None else float(shop.get("default_shipping", 0.0))
    if shipping < 0 or shipping > 100:
        return None, "nietypowy koszt dostawy"
    color = raw.color or detect_color(raw.title, product.get("colors", {}))
    return Offer(
        market=market,
        shop=shop["name"],
        seller=seller,
        seller_verified=verified,
        title=raw.title.strip()[:200],
        color=color,
        price=raw.price,
        currency=currency,
        shipping=shipping,
        availability=raw.availability,
        availability_text=raw.availability_text,
        condition="new",
        sim_free=True,
        contract=False,
        url=raw.url,
        checked_at=now,
        source=source,
        gtin=raw.gtin,
    ), None


def parse_datetime_loose(value: str | None) -> datetime | None:
    """'2026-12-18 05:16:10' / ISO-8601 → datetime UTC (naiwne traktowane jako UTC)."""
    if not value:
        return None
    from datetime import timezone
    v = value.strip().replace("Z", "+00:00")
    for fmt in (None, "%Y-%m-%d %H:%M:%S", "%Y-%m-%d"):
        try:
            dt = datetime.fromisoformat(v) if fmt is None else datetime.strptime(v, fmt)
            return dt if dt.tzinfo else dt.replace(tzinfo=timezone.utc)
        except ValueError:
            continue
    return None
