"""
Feed produktowy sklepu w XML – format Google Merchant (RSS/Atom z przestrzenią g:) albo Ceneo.
Takie feedy udostępniają sieci afiliacyjne (np. Webepartners, Convertiser, TradeDoubler, Impact)
oraz programy partnerskie sklepów po akceptacji wydawcy. Adres feedu trzymaj w sekrecie (env).
"""
from __future__ import annotations

import xml.etree.ElementTree as ET
from datetime import datetime, timezone

from ..matching import normalize_availability, normalize_condition, parse_price
from ..model import RawOffer, SourceDisabled, SourceError

TYPE = "merchant-feed"
G = "{http://base.google.com/ns/1.0}"
ATOM = "{http://www.w3.org/2005/Atom}"

# Ceneo: kody dostępności (atrybut avail)
CENEO_AVAIL = {"1": "in_stock", "3": "in_stock", "7": "limited", "14": "limited", "90": "limited", "99": "unknown", "110": "preorder"}


def required_env(method: dict) -> list[str]:
    return [method["feed_url_env"]] if method.get("feed_url_env") else []


def _text(el, *names) -> str | None:
    for n in names:
        child = el.find(n)
        if child is not None:
            if child.text and child.text.strip():
                return child.text.strip()
            href = child.get("href")
            if href:
                return href.strip()
    return None


def _money(value: str | None) -> tuple[float | None, str | None]:
    """'1299.00 GBP' → (1299.0, 'GBP')"""
    if not value:
        return None, None
    parts = value.replace("\u00a0", " ").split()
    currency = next((p.upper() for p in parts if len(p) == 3 and p.isalpha()), None)
    return parse_price(value), currency


def _sale_active(window: str | None, now: datetime) -> bool:
    if not window:
        return True
    try:
        start_s, end_s = window.split("/")
        start = datetime.fromisoformat(start_s.replace("Z", "+00:00"))
        end = datetime.fromisoformat(end_s.replace("Z", "+00:00"))
        if start.tzinfo is None:
            start = start.replace(tzinfo=timezone.utc)
        if end.tzinfo is None:
            end = end.replace(tzinfo=timezone.utc)
        return start <= now <= end
    except ValueError:
        return False


def parse_google(xml_bytes: bytes, now: datetime) -> list[RawOffer]:
    out: list[RawOffer] = []
    root = ET.fromstring(xml_bytes)
    items = root.iter("item") if root.find(".//item") is not None else root.iter(ATOM + "entry")
    for it in items:
        title = _text(it, G + "title", "title", ATOM + "title") or ""
        if "iphone" not in title.lower():
            continue
        price, currency = _money(_text(it, G + "price"))
        sale, sale_cur = _money(_text(it, G + "sale_price"))
        if sale is not None and _sale_active(_text(it, G + "sale_price_effective_date"), now):
            price, currency = sale, sale_cur or currency
        shipping = None
        ship_el = it.find(G + "shipping")
        if ship_el is not None:
            shipping, _ = _money(_text(ship_el, G + "price"))
        out.append(RawOffer(
            title=title,
            price=price,
            currency=currency,
            url=_text(it, G + "link", "link", ATOM + "link") or "",
            shipping=shipping,
            availability=normalize_availability(_text(it, G + "availability")),
            availability_text=_text(it, G + "availability"),
            condition=normalize_condition(_text(it, G + "condition")),
            seller=_text(it, G + "seller", G + "store"),
            color=_text(it, G + "color"),
            gtin=_text(it, G + "gtin"),
        ))
    return out


def parse_ceneo(xml_bytes: bytes) -> list[RawOffer]:
    out: list[RawOffer] = []
    root = ET.fromstring(xml_bytes)
    for o in root.iter("o"):
        title = _text(o, "name") or ""
        if "iphone" not in title.lower():
            continue
        attrs = {(a.get("name") or "").strip().lower(): (a.text or "").strip() for a in o.iter("a")}
        out.append(RawOffer(
            title=title,
            price=parse_price(o.get("price")),
            currency="PLN",
            url=(o.get("url") or "").strip(),
            availability=CENEO_AVAIL.get((o.get("avail") or "").strip(), "unknown"),
            condition=normalize_condition(attrs.get("stan") or attrs.get("condition")),
            color=attrs.get("kolor") or attrs.get("color"),
            gtin=attrs.get("ean") or attrs.get("gtin"),
        ))
    return out


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    url = ctx.env.get(method["feed_url_env"]) if method.get("feed_url_env") else method.get("feed_url")
    if not url:
        raise SourceDisabled("brak adresu feedu (feed_url lub sekret feed_url_env)")
    body = ctx.http.get(url, headers={"Accept": "application/xml,text/xml,*/*"}).body
    try:
        if method.get("format", "google") == "ceneo":
            return parse_ceneo(body)
        return parse_google(body, ctx.now)
    except ET.ParseError as e:
        raise SourceError(f"błędny XML feedu: {e}") from None
