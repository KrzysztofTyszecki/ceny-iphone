"""
Keepa API (płatne, oficjalne API serwisu Keepa ze śledzeniem cen Amazon).
Alternatywa dla Creators API, gdy nie masz konta Associates z wymaganą sprzedażą.
Dokumentacja: https://keepa.com/#!discuss/t/product-object/116 , domena 2 = amazon.co.uk.
"""
from __future__ import annotations

from datetime import datetime, timezone
from urllib.parse import urlencode

from ..model import RawOffer, SourceDisabled, SourceError

TYPE = "keepa-api"
KEEPA_EPOCH_MINUTES = 21564000  # czas Keepa = minuty od 2011-01-01


def required_env(method: dict) -> list[str]:
    return [method.get("api_key_env", "KEEPA_API_KEY")]


def keepa_time(minutes: int | None) -> datetime | None:
    if not minutes or minutes <= 0:
        return None
    return datetime.fromtimestamp((minutes + KEEPA_EPOCH_MINUTES) * 60, tz=timezone.utc)


AVAILABILITY_AMAZON = {0: "in_stock", 1: "preorder", 2: "unknown", 3: "limited", 4: "limited"}


def parse_response(data: dict, domain_host: str) -> list[RawOffer]:
    out: list[RawOffer] = []
    for p in data.get("products") or []:
        asin = p.get("asin")
        current = ((p.get("stats") or {}).get("current")) or []
        amazon_price = current[0] if current else -1   # indeks 0 = cena sprzedawana przez Amazon (w pensach)
        if amazon_price is None or amazon_price <= 0:
            continue  # Amazon nie sprzedaje teraz sam tego wariantu
        out.append(RawOffer(
            title=p.get("title") or "",
            price=amazon_price / 100.0,
            currency="GBP",
            url=f"https://{domain_host}/dp/{asin}",
            availability=AVAILABILITY_AMAZON.get(p.get("availabilityAmazon"), "unknown"),
            condition="new",
            seller="Amazon",
            source_updated_at=keepa_time(p.get("lastUpdate")),
        ))
    return out


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    asins = [a.strip() for a in method.get("asins", []) if a and a.strip()]
    if not asins:
        raise SourceDisabled("uzupełnij listę ASIN w config.toml")
    key = ctx.env.get(required_env(method)[0])
    query = urlencode({"key": key, "domain": method.get("domain", 2), "asin": ",".join(asins), "stats": 1, "history": 0})
    data = ctx.http.get("https://api.keepa.com/product?" + query, headers={"Accept": "application/json"}).json()
    if data.get("error"):
        raise SourceError(f"Keepa: {data['error']}")
    return parse_response(data, method.get("domain_host", "www.amazon.co.uk"))
