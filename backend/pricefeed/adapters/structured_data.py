"""
Dane strukturalne ze strony produktu (schema.org JSON-LD / microdata / meta product:price).

To NIE jest oficjalne API. Sklepy publikują te dane dla wyszukiwarek, więc są dość stabilne,
ale: strona może zablokować automat (Cloudflare/Akamai), zmienić markup albo zabronić dostępu
w robots.txt – wtedy źródło zgłasza błąd i aplikacja zachowuje ostatnią poprawną cenę (max 72 h).
Adapter respektuje robots.txt, przedstawia się uczciwym User-Agentem i odpytuje każdy adres
najwyżej raz na przebieg (domyślnie 2× dziennie) z kilkusekundowymi odstępami.
"""
from __future__ import annotations

import json
import re
from html.parser import HTMLParser

from ..matching import normalize_availability, normalize_condition, parse_price
from ..model import RawOffer, SourceDisabled, SourceError

TYPE = "structured-data"

# Teksty, po których sklepy podają sprzedawcę marketplace, gdy JSON-LD go nie zawiera.
SELLER_MARKERS = [
    r"Sprzedaż i wysyłka przez",
    r"Sprzedaje i wysyła",
    r"Sprzedawca:",
    r"Sold and (?:shipped|dispatched|fulfilled) by",
    r"Sold by",
]


def required_env(method: dict) -> list[str]:
    return []


class _PageParser(HTMLParser):
    def __init__(self):
        super().__init__(convert_charrefs=True)
        self.ld_blocks: list[str] = []
        self.meta: dict[str, str] = {}
        self.itemprops: dict[str, str] = {}
        self.text_parts: list[str] = []
        self._in_ld = False
        self._skip = 0
        self._buf: list[str] = []
        self._pending_prop: str | None = None

    def handle_starttag(self, tag, attrs):
        a = {k.lower(): (v or "") for k, v in attrs}
        if tag == "script":
            if "ld+json" in a.get("type", "").lower():
                self._in_ld = True
                self._buf = []
            else:
                self._skip += 1
            return
        if tag == "style":
            self._skip += 1
            return
        if tag == "meta":
            key = (a.get("property") or a.get("name") or a.get("itemprop") or "").lower()
            if key and "content" in a:
                self.meta.setdefault(key, a["content"])
        prop = a.get("itemprop")
        if prop:
            val = a.get("content") or a.get("href") or a.get("value")
            if val:
                self.itemprops.setdefault(prop, val)
            else:
                self._pending_prop = prop

    def handle_endtag(self, tag):
        if tag == "script":
            if self._in_ld:
                self.ld_blocks.append("".join(self._buf))
                self._in_ld = False
            elif self._skip:
                self._skip -= 1
        elif tag == "style" and self._skip:
            self._skip -= 1

    def handle_data(self, data):
        if self._in_ld:
            self._buf.append(data)
            return
        if self._skip:
            return
        if self._pending_prop and data.strip():
            self.itemprops.setdefault(self._pending_prop, data.strip())
            self._pending_prop = None
        if data.strip():
            self.text_parts.append(data.strip())


def _types(node: dict) -> set[str]:
    t = node.get("@type")
    if isinstance(t, list):
        return {str(x) for x in t}
    return {str(t)} if t else set()


def _walk(obj):
    if isinstance(obj, dict):
        yield obj
        for v in obj.values():
            yield from _walk(v)
    elif isinstance(obj, list):
        for v in obj:
            yield from _walk(v)


def _as_list(v):
    if v is None:
        return []
    return v if isinstance(v, list) else [v]


def _name(v) -> str | None:
    if isinstance(v, dict):
        return v.get("name") or v.get("legalName")
    if isinstance(v, str):
        return v
    return None


def _shipping(offer: dict) -> float | None:
    for sd in _as_list(offer.get("shippingDetails")):
        if isinstance(sd, dict):
            rate = sd.get("shippingRate")
            if isinstance(rate, dict):
                val = parse_price(rate.get("value"))
                if val is not None:
                    return val
    return None


def offers_from_jsonld(blocks: list[str], page_url: str) -> list[RawOffer]:
    out: list[RawOffer] = []
    for block in blocks:
        try:
            data = json.loads(block.strip(), strict=False)
        except ValueError:
            continue
        for node in _walk(data):
            types = _types(node)
            if not types & {"Product", "IndividualProduct", "ProductModel"}:
                continue
            title = node.get("name") or ""
            color = node.get("color") if isinstance(node.get("color"), str) else None
            gtin = next((str(node[k]) for k in ("gtin13", "gtin", "gtin12", "gtin14", "ean") if node.get(k)), None)
            for off in _as_list(node.get("offers")):
                if not isinstance(off, dict):
                    continue
                off_types = _types(off)
                nested = [o for o in _as_list(off.get("offers")) if isinstance(o, dict)]
                candidates = nested if ("AggregateOffer" in off_types and nested) else [off]
                for o in candidates:
                    is_aggregate = "AggregateOffer" in _types(o)
                    price = parse_price(o.get("price"))
                    if price is None and isinstance(o.get("priceSpecification"), dict):
                        price = parse_price(o["priceSpecification"].get("price"))
                    if price is None and is_aggregate:
                        price = parse_price(o.get("lowPrice"))
                    currency = o.get("priceCurrency") or (o.get("priceSpecification") or {}).get("priceCurrency")
                    url = o.get("url") if isinstance(o.get("url"), str) and o.get("url", "").startswith("https://") else page_url
                    out.append(RawOffer(
                        title=title,
                        price=price,
                        currency=str(currency).upper() if currency else None,
                        url=url,
                        shipping=_shipping(o),
                        availability=normalize_availability(o.get("availability")),
                        availability_text=None,
                        condition=normalize_condition(o.get("itemCondition") or node.get("itemCondition")),
                        seller=_name(o.get("seller")),
                        color=color,
                        gtin=gtin,
                        flags={"aggregate_offer"} if is_aggregate else set(),
                    ))
    return out


def offers_from_microdata(p: _PageParser, page_url: str) -> list[RawOffer]:
    price = parse_price(p.itemprops.get("price") or p.meta.get("product:price:amount") or p.meta.get("og:price:amount"))
    if price is None:
        return []
    currency = p.itemprops.get("priceCurrency") or p.meta.get("product:price:currency") or p.meta.get("og:price:currency")
    title = p.itemprops.get("name") or p.meta.get("og:title") or ""
    return [RawOffer(
        title=title,
        price=price,
        currency=currency.upper() if currency else None,
        url=page_url,
        availability=normalize_availability(p.itemprops.get("availability") or p.meta.get("product:availability")),
        condition=normalize_condition(p.itemprops.get("itemCondition") or p.meta.get("product:condition")),
    )]


def seller_from_text(text: str) -> str | None:
    for marker in SELLER_MARKERS:
        m = re.search(marker + r"\s*:?\s*([A-ZĄĆĘŁŃÓŚŹŻa-ząćęłńóśźż0-9][\w .&'’,-]{1,60}?)(?=\s{2,}|\s*[|•·\n]|$|\s+(?:Dostaw|Deliver|Zwrot|Return|Porównaj|Compare))", text)
        if m:
            return m.group(1).strip(" .,-")
    return None


def parse_page(html: str, page_url: str) -> list[RawOffer]:
    p = _PageParser()
    try:
        p.feed(html)
        p.close()
    except Exception:  # bardzo zepsuty HTML – próbujemy z tym, co zebrano
        pass
    offers = offers_from_jsonld(p.ld_blocks, page_url) or offers_from_microdata(p, page_url)
    if offers and all(not o.seller for o in offers):
        seller = seller_from_text("  ".join(p.text_parts))
        if seller:
            for o in offers:
                if "aggregate_offer" not in o.flags:
                    o.seller = seller
    return offers


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    urls = [u for u in method.get("urls", []) if isinstance(u, str) and u.startswith("https://")]
    if not urls:
        raise SourceDisabled("brak adresów produktów (urls) w config.toml")
    offers: list[RawOffer] = []
    errors: list[str] = []
    for url in urls:
        blocked = ctx.http.robots_check(url)
        if blocked:
            errors.append(blocked)
            continue
        try:
            resp = ctx.http.get(url, polite=True, headers={
                "Accept": "text/html,application/xhtml+xml",
                "Accept-Language": "pl-PL,pl;q=0.9" if shop["market"] == "PL" else "en-GB,en;q=0.9",
            }, max_bytes=8 * 1024 * 1024)
        except SourceError as e:
            errors.append(f"{e}")
            continue
        page_offers = parse_page(resp.text(), url)
        if not page_offers:
            errors.append("brak danych o cenie (schema.org) na stronie – możliwa zmiana strony lub blokada")
        offers.extend(page_offers)
    if not offers and errors:
        counts: dict[str, int] = {}
        for e in errors:
            counts[e] = counts.get(e, 0) + 1
        raise SourceError("; ".join(f"{e}" + (f" (×{n})" if n > 1 else "") for e, n in counts.items()))
    return offers
