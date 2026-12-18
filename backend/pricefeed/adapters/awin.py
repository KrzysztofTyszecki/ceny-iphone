"""
Awin – oficjalny feed produktowy reklamodawcy (CSV, zwykle gzip) dla zaakceptowanych wydawców.
Currys (UK) udostępnia przez Awin dzienny feed z cenami (program 1599).
Link „Create-a-Feed" zawiera klucz API, dlatego trzymaj go w sekrecie (zmienna środowiskowa).
"""
from __future__ import annotations

import csv
import io

from ..matching import normalize_availability, normalize_condition, parse_datetime_loose, parse_price
from ..model import RawOffer, SourceDisabled

TYPE = "awin-feed"


def required_env(method: dict) -> list[str]:
    return [method.get("feed_url_env", "AWIN_FEED_URL")]


def _first(row: dict, *cols: str) -> str | None:
    for c in cols:
        v = row.get(c)
        if v not in (None, ""):
            return v
    return None


def _availability(row: dict) -> str:
    in_stock = (row.get("in_stock") or "").strip().lower()
    if in_stock in ("1", "yes", "true", "y"):
        return "in_stock"
    status = normalize_availability(row.get("stock_status"))
    if status != "unknown":
        return status
    if in_stock in ("0", "no", "false", "n"):
        return "out_of_stock"
    return "unknown"


def parse_csv(text: str, advertiser_ids: set[str] | None = None) -> list[RawOffer]:
    out: list[RawOffer] = []
    reader = csv.DictReader(io.StringIO(text))
    for row in reader:
        row = {(k or "").strip().lower(): (v or "").strip() for k, v in row.items()}
        if advertiser_ids and row.get("merchant_id") not in advertiser_ids:
            continue
        title = _first(row, "product_name", "title") or ""
        low = title.lower()
        if "iphone" not in low or "18" not in low:
            continue  # szybki filtr – feed Currys ma dziesiątki tysięcy pozycji
        out.append(RawOffer(
            title=title,
            price=parse_price(_first(row, "search_price", "store_price", "display_price")),
            currency=(_first(row, "currency") or "").upper() or None,
            url=_first(row, "merchant_deep_link", "aw_deep_link") or "",
            shipping=parse_price(row.get("delivery_cost")) if row.get("delivery_cost") else None,
            availability=_availability(row),
            availability_text=row.get("stock_status") or None,
            condition=normalize_condition(row.get("condition")),
            seller=_first(row, "merchant_name"),
            color=_first(row, "colour", "color"),
            gtin=_first(row, "ean", "product_gtin", "upc"),
            source_updated_at=parse_datetime_loose(row.get("last_updated")),
        ))
    return out


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    url = ctx.env.get(required_env(method)[0])
    if not url:
        raise SourceDisabled("brak sekretu z linkiem do feedu Awin")
    resp = ctx.http.get(url, headers={"Accept": "text/csv,application/gzip,*/*"})
    ids = {str(i) for i in method.get("advertiser_ids", [])} or None
    return parse_csv(resp.text(), ids)
