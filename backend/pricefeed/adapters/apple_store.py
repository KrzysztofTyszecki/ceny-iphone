"""
Apple Store (apple.com/<kraj>/shop/buy-iphone/…): strona „Buy" zawiera w skrypcie listę wszystkich
wariantów z numerem części, pełną nazwą (model, pojemność, kolor) i ceną, np.
  {"sku":"MJXP4","partNumber":"MJXP4QN/A","price":{"fullPrice":1299.00},"category":"iphone","name":"iPhone 18 Pro Max 256GB Silver"}
JSON-LD tej strony podaje tylko „od … do …" dla całej rodziny, więc nie wystarcza.
To nie jest oficjalne API – jeśli Apple zmieni stronę, źródło zgłosi błąd.
"""
from __future__ import annotations

import re

from ..model import RawOffer, SourceDisabled, SourceError

TYPE = "apple-store"

_PART = re.compile(r'"partNumber"\s*:\s*"([A-Z0-9]{4,6}[A-Z]{0,2}/[A-Z])"')
_PRICE = re.compile(r'"fullPrice"\s*:\s*"?([\d.]+)')
_NAME = re.compile(r'"name"\s*:\s*"([^"]{3,120})"')
_CURRENCY = re.compile(r'"currency"\s*:\s*"([A-Z]{3})"')


def required_env(method: dict) -> list[str]:
    return []


def parse_variants(html: str, page_url: str, default_currency: str) -> list[RawOffer]:
    m = _CURRENCY.search(html)
    currency = m.group(1) if m else default_currency
    out: dict[str, RawOffer] = {}
    for pm in _PART.finditer(html):
        part = pm.group(1)
        if part in out:
            continue
        # tylko do następnego wariantu – żeby nie wziąć ceny ani nazwy sąsiada
        window = html[pm.end(): pm.end() + 300].split('"partNumber"', 1)[0]
        price = _PRICE.search(window)
        name = _NAME.search(window)
        if not price or not name:
            continue
        try:
            value = float(price.group(1))
        except ValueError:
            continue
        out[part] = RawOffer(title=name.group(1), price=value, currency=currency, url=page_url, gtin=None)
    return list(out.values())


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    urls = [u for u in method.get("urls", []) if isinstance(u, str) and u.startswith("https://")]
    if not urls:
        raise SourceDisabled("brak adresu strony Apple (urls)")
    offers: list[RawOffer] = []
    for url in urls:
        blocked = ctx.http.robots_check(url)
        if blocked:
            raise SourceError(blocked)
        resp = ctx.http.get(url, polite=True, headers={"Accept": "text/html", "Accept-Language": "en-GB,en;q=0.9"},
                            max_bytes=10 * 1024 * 1024)
        offers.extend(parse_variants(resp.text(), url, method.get("currency", "GBP")))
    if not offers:
        raise SourceError("nie znaleziono listy wariantów na stronie Apple (zmiana strony?)")
    return offers
