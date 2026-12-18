from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone


def iso(dt: datetime) -> str:
    return dt.astimezone(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")


@dataclass
class RawOffer:
    """Oferta w postaci surowej – tak, jak podało ją źródło (przed walidacją)."""
    title: str
    price: float | None
    currency: str | None
    url: str
    shipping: float | None = None
    availability: str = "unknown"          # in_stock | limited | preorder | out_of_stock | unknown
    availability_text: str | None = None
    condition: str | None = None           # new | used | refurbished | None (brak informacji)
    seller: str | None = None
    color: str | None = None
    gtin: str | None = None
    source_updated_at: datetime | None = None
    flags: set[str] = field(default_factory=set)   # np. {"aggregate_offer"}


@dataclass
class Offer:
    """Zaakceptowana oferta – dokładnie w formacie feedu czytanym przez aplikację."""
    market: str
    shop: str
    seller: str
    seller_verified: bool
    title: str
    color: str | None
    price: float
    currency: str
    shipping: float
    availability: str
    availability_text: str | None
    condition: str
    sim_free: bool
    contract: bool
    url: str
    checked_at: datetime
    source: str
    gtin: str | None = None

    def to_json(self) -> dict:
        return {
            "market": self.market,
            "shop": self.shop,
            "seller": self.seller,
            "sellerVerified": self.seller_verified,
            "title": self.title,
            "color": self.color,
            "price": round(self.price, 2),
            "currency": self.currency,
            "shipping": round(self.shipping, 2),
            "availability": self.availability,
            "availabilityText": self.availability_text,
            "condition": self.condition,
            "simFree": self.sim_free,
            "contract": self.contract,
            "url": self.url,
            "checkedAt": iso(self.checked_at),
            "source": self.source,
            "gtin": self.gtin,
        }


@dataclass
class SourceResult:
    shop: str
    market: str
    status: str                  # ok | no_match | error | disabled
    method: str | None
    message: str | None
    checked_at: datetime
    offers: list[Offer] = field(default_factory=list)
    rejected: dict[str, int] = field(default_factory=dict)

    def to_json(self) -> dict:
        return {
            "shop": self.shop,
            "market": self.market,
            "status": self.status,
            "method": self.method,
            "message": self.message,
            "checkedAt": iso(self.checked_at),
            "offers": len(self.offers),
            "rejected": self.rejected,
        }


class SourceDisabled(Exception):
    """Metoda nie może działać (np. brak klucza API / brak skonfigurowanych adresów)."""


class SourceError(Exception):
    """Źródło nie odpowiedziało poprawnie (HTTP, format, blokada botów…)."""
