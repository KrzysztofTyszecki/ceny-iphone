"""
Amazon Creators API (oficjalny następca PA-API 5, wycofanego w 2026 r.).

Wymaga konta Amazon Associates (UK) z dostępem do Creators API i poświadczeń OAuth 2.0
(Credential ID / Secret) wygenerowanych w Associates Central. Dokumentacja:
https://affiliate-program.amazon.com/creatorsapi/docs/en-us/introduction
"""
from __future__ import annotations

from ..matching import normalize_availability, normalize_condition
from ..model import RawOffer, SourceDisabled, SourceError

TYPE = "amazon-creators-api"
API_URL = "https://creatorsapi.amazon/catalog/v1/getItems"
RESOURCES = [
    "itemInfo.title",
    "offersV2.listings.price",
    "offersV2.listings.availability",
    "offersV2.listings.condition",
    "offersV2.listings.merchantInfo",
    "offersV2.listings.isBuyBoxWinner",
]


def required_env(method: dict) -> list[str]:
    return [method.get("client_id_env", "AMAZON_CREATORS_CLIENT_ID"),
            method.get("client_secret_env", "AMAZON_CREATORS_CLIENT_SECRET"),
            method.get("partner_tag_env", "AMAZON_PARTNER_TAG")]


def _g(d, *keys):
    """Odczyt odporny na camelCase / PascalCase (Creators API vs dawne PA-API)."""
    if not isinstance(d, dict):
        return None
    for k in keys:
        for variant in (k, k[:1].upper() + k[1:], k[:1].lower() + k[1:]):
            if variant in d:
                return d[variant]
    return None


def parse_response(data: dict, marketplace_host: str) -> list[RawOffer]:
    out: list[RawOffer] = []
    items = _g(_g(data, "itemsResult"), "items") or []
    for item in items:
        asin = _g(item, "asin") or ""
        title = _g(_g(_g(item, "itemInfo"), "title"), "displayValue") or ""
        url = f"https://{marketplace_host}/dp/{asin}" if asin else ""
        for listing in _g(_g(item, "offersV2"), "listings") or []:
            money = _g(_g(listing, "price"), "money") or {}
            amount = _g(money, "amount")
            out.append(RawOffer(
                title=title,
                price=float(amount) if amount is not None else None,
                currency=_g(money, "currency"),
                url=url,
                availability=normalize_availability(_g(_g(listing, "availability"), "type")),
                availability_text=_g(_g(listing, "availability"), "message"),
                condition=normalize_condition(_g(_g(listing, "condition"), "value")),
                seller=_g(_g(listing, "merchantInfo"), "name"),
            ))
    return out


def fetch(shop: dict, method: dict, ctx) -> list[RawOffer]:
    asins = [a.strip() for a in method.get("asins", []) if a and a.strip()]
    if not asins:
        raise SourceDisabled("uzupełnij listę ASIN (warianty 256 GB) w config.toml")
    client_id, client_secret, tag = (ctx.env.get(k) for k in required_env(method))
    token_url = method.get("token_url", "https://api.amazon.co.uk/auth/o2/token")
    marketplace = method.get("marketplace", "www.amazon.co.uk")

    token_resp = ctx.http.post_json(token_url, {
        "grant_type": "client_credentials",
        "client_id": client_id,
        "client_secret": client_secret,
        "scope": "creatorsapi::default",
    })
    token = token_resp.json().get("access_token")
    if not token:
        raise SourceError("Creators API: brak access_token w odpowiedzi")

    offers: list[RawOffer] = []
    errors: list[str] = []
    for i in range(0, len(asins), 10):  # GetItems: maks. 10 ASIN na zapytanie
        resp = ctx.http.post_json(API_URL, {
            "itemIds": asins[i:i + 10],
            "itemIdType": "ASIN",
            "marketplace": marketplace,
            "partnerTag": tag,
            "condition": "New",
            "resources": RESOURCES,
        }, headers={"Authorization": f"Bearer {token}", "x-marketplace": marketplace})
        data = resp.json()
        for err in _g(data, "errors") or []:
            errors.append(str(_g(err, "message") or err))
        offers.extend(parse_response(data, marketplace))
    if not offers and errors:
        raise SourceError("Creators API: " + "; ".join(errors[:3]))
    return offers
