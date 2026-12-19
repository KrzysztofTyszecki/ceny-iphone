#!/usr/bin/env python3
"""
Agregator cen → prices.json, prices-512.json … (schemat 1) dla aplikacji „Ceny iPhone".

    python backend/aggregator.py --config backend/config.toml --out-dir public

Jeden plik na wariant z [[variants]] (256 GB → prices.json, 512 GB → prices-512.json).

Tylko biblioteka standardowa (Python ≥ 3.11). Sekrety (klucze API, linki do feedów)
są czytane ze zmiennych środowiskowych i nigdy nie trafiają do wyniku.
Kod wyjścia: 0 – feed zapisany (nawet jeśli część źródeł zgłosiła błąd), 2 – błąd konfiguracji.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import sys
import tomllib
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

from pricefeed.adapters import ADAPTERS  # noqa: E402
from pricefeed.matching import MARKET_CURRENCY, evaluate, normalize  # noqa: E402
from pricefeed.model import SourceDisabled, SourceError, SourceResult, iso  # noqa: E402
from pricefeed.net import Http  # noqa: E402

SCHEMA = 1
METHOD_OVERRIDES = ("seller_missing", "seller_allow", "sim_free_by_default", "default_shipping", "assume_new_if_missing")


@dataclass
class Context:
    http: Http
    now: datetime
    env: dict = field(default_factory=dict)
    max_age_hours: float = 48.0


def variants(cfg: dict) -> list[dict]:
    """Warianty z [[variants]]; stary format (id i storage_gb w [product]) = jeden wariant → prices.json."""
    found = cfg.get("variants")
    if found:
        return found
    product = cfg.get("product") or {}
    return [{"id": product.get("id"), "storage_gb": product.get("storage_gb"), "output": "prices.json",
             "gtins": product.get("gtins", [])}]


def product_for(cfg: dict, variant: dict) -> dict:
    """Reguły dopasowania dla wariantu = wspólne [product] + id, pojemność i EAN-y wariantu."""
    return cfg["product"] | {"id": variant["id"], "storage_gb": int(variant["storage_gb"]), "gtins": variant.get("gtins", [])}


_SUFFIX = re.compile(r"(.+)_(\d+)")


def resolve_method(method: dict, storage: int, storages: set[int]) -> dict:
    """`urls_512` → `urls` dla wariantu 512 GB; klucze innych pojemności znikają, klucze bez sufiksu zostają."""
    out = {}
    for key, value in method.items():
        m = _SUFFIX.fullmatch(key)
        if m and int(m.group(2)) in storages:
            continue
        out[key] = value
    for key, value in method.items():
        m = _SUFFIX.fullmatch(key)
        if m and int(m.group(2)) == storage:
            out[m.group(1)] = value
    return out


def shops_for(cfg: dict, storage: int) -> list[dict]:
    storages = {int(v["storage_gb"]) for v in variants(cfg)}
    return [shop | {"methods": [resolve_method(m, storage, storages) for m in shop["methods"]]} for shop in cfg.get("shops", [])]


def validate_config(cfg: dict) -> None:
    product = cfg.get("product") or {}
    if "require_all" not in product:
        raise ValueError("[product] brak klucza 'require_all'")
    ids, outputs = set(), set()
    for v in variants(cfg):
        for key in ("id", "storage_gb", "output"):
            if not v.get(key):
                raise ValueError(f"[[variants]] brak klucza '{key}'")
        if not re.fullmatch(r"[a-z0-9-]+\.json", v["output"]):
            raise ValueError(f"[[variants]] {v['id']}: output musi być nazwą pliku .json (bez katalogów)")
        if v["id"] in ids or v["output"] in outputs:
            raise ValueError(f"[[variants]] zduplikowany wariant {v['id']} / {v['output']}")
        ids.add(v["id"])
        outputs.add(v["output"])
    names = set()
    for shop in cfg.get("shops", []):
        for key in ("name", "market", "methods"):
            if key not in shop:
                raise ValueError(f"[[shops]] brak klucza '{key}' ({shop.get('name', '?')})")
        if shop["market"] not in MARKET_CURRENCY:
            raise ValueError(f"{shop['name']}: market musi być UK albo PL")
        key = (shop["market"], shop["name"].lower())
        if key in names:
            raise ValueError(f"zduplikowany sklep {shop['name']} ({shop['market']})")
        names.add(key)
        for m in shop["methods"]:
            if m.get("type") not in ADAPTERS:
                raise ValueError(f"{shop['name']}: nieznana metoda '{m.get('type')}' (dostępne: {', '.join(ADAPTERS)})")


def run_shop(shop: dict, product: dict, ctx: Context) -> SourceResult:
    name, market = shop["name"], shop["market"]
    if not shop.get("enabled", True):
        return SourceResult(name, market, "disabled", None, "wyłączone w config.toml", ctx.now)

    notes: list[str] = []
    failed_method: str | None = None
    for method in shop["methods"]:
        if not method.get("enabled", True):
            continue
        adapter = ADAPTERS[method["type"]]
        missing = [k for k in adapter.required_env(method) if not ctx.env.get(k)]
        if missing:
            notes.append(f"{method['type']}: brak sekretu {', '.join(missing)}")
            continue
        try:
            raw = adapter.fetch(shop, method, ctx)
        except SourceDisabled as e:
            notes.append(f"{method['type']}: {e}")
            continue
        except SourceError as e:
            notes.append(f"{method['type']}: {e}")
            failed_method = failed_method or method["type"]
            continue  # spróbuj kolejnej metody (np. Keepa po Creators API)
        except Exception as e:  # błąd w adapterze nie może zatrzymać całego przebiegu
            notes.append(f"{method['type']}: nieoczekiwany błąd {type(e).__name__}: {e}")
            failed_method = failed_method or method["type"]
            continue

        # ustawienia metody mogą nadpisać ustawienia sklepu (np. seller_missing tylko dla stron produktów)
        effective = shop | {k: method[k] for k in METHOD_OVERRIDES if k in method}
        rejected: dict[str, int] = {}
        unique: dict[tuple, object] = {}
        for r in raw:
            offer, reason = evaluate(r, effective, product, method["type"], ctx.now, ctx.max_age_hours)
            if offer is None:
                rejected[reason] = rejected.get(reason, 0) + 1
                continue
            # Ta sama oferta bywa opisana na kilku stronach (np. warianty kolorów w JSON-LD każdej karty).
            key = (normalize(offer.color or offer.title), round(offer.price, 2), offer.availability)
            prev = unique.get(key)
            if prev is None or (_url_matches_color(offer) and not _url_matches_color(prev)):
                unique[key] = offer
        accepted = list(unique.values())
        status = "ok" if accepted else "no_match"
        message = None if accepted else (
            "brak oferty spełniającej kryteria" + (f" (odrzucono: {_top(rejected)})" if rejected else " (źródło nie zwróciło ofert)")
        )
        return SourceResult(name, market, status, method["type"], message, ctx.now, accepted, rejected)

    if failed_method:
        return SourceResult(name, market, "error", failed_method, "; ".join(notes)[:400], ctx.now)
    # żadna metoda nie mogła ruszyć (brak kluczy / adresów)
    return SourceResult(name, market, "disabled", None, "; ".join(notes) or "brak metod", ctx.now)


def _url_matches_color(offer) -> bool:
    """Czy link prowadzi do karty właściwego koloru (np. „…-srebrny-…" dla Silver)."""
    if not offer.color:
        return False
    url = normalize(offer.url)
    names = [offer.color, *COLOR_ALIASES.get(offer.color, [])]
    return any(normalize(n) in url for n in names)


def _top(rejected: dict[str, int]) -> str:
    return ", ".join(f"{k} ×{v}" for k, v in sorted(rejected.items(), key=lambda kv: -kv[1])[:3])


COLOR_ALIASES: dict[str, list[str]] = {}


def build_feed(cfg: dict, ctx: Context, variant: dict | None = None) -> dict:
    variant = variant or variants(cfg)[0]
    product = product_for(cfg, variant)
    shops = shops_for(cfg, product["storage_gb"])
    COLOR_ALIASES.clear()
    COLOR_ALIASES.update(product.get("colors", {}))
    results = [run_shop(shop, product, ctx) for shop in shops]
    return {
        "schema": SCHEMA,
        "product": product["id"],
        "generatedAt": iso(ctx.now),
        "offers": [o.to_json() for r in results for o in r.offers],
        "sources": [r.to_json() for r in results],
        "device": device_section(product, shops, results),
    }


def device_section(product: dict, shops_cfg: list[dict], results: list[SourceResult]) -> dict:
    """Sklepy ze stronami produktów (structured-data), które telefon może odczytać sam,
    gdy serwer jest blokowany. Telefon czyta tylko te ze statusem serwera „error"."""
    status = {(r.market, r.shop): r.status for r in results}
    shops = []
    for shop in shops_cfg:
        if not shop.get("enabled", True):
            continue
        for method in shop["methods"]:
            if method.get("type") != "structured-data" or not method.get("enabled", True):
                continue
            urls = [u for u in method.get("urls", []) if isinstance(u, str) and u.startswith("https://")]
            if not urls:
                continue
            eff = shop | {k: method[k] for k in METHOD_OVERRIDES if k in method}
            shops.append({
                "name": shop["name"],
                "market": shop["market"],
                "urls": urls,
                "sellerAllow": eff.get("seller_allow", [shop["name"]]),
                "sellerMissing": eff.get("seller_missing", "reject"),
                "simFreeByDefault": bool(eff.get("sim_free_by_default", False)),
                "defaultShipping": float(eff.get("default_shipping", 0.0)),
                "assumeNewIfMissing": bool(eff.get("assume_new_if_missing", True)),
                "serverStatus": status.get((shop["market"], shop["name"])),
            })
            break
    return {
        "product": {
            "requireAll": product["require_all"],
            "storageGb": product["storage_gb"],
            "colors": product.get("colors", {}),
            "gtins": product.get("gtins", []),
        },
        "shops": shops,
    }


def print_summary(feed: dict, name: str = "prices.json") -> None:
    print(f"{name} ({feed['product']}) – {feed['generatedAt']} – ofert: {len(feed['offers'])}")
    for s in feed["sources"]:
        print(f"  [{s['status']:>8}] {s['market']} {s['shop']:<14} {s['method'] or '-':<20} {s['offers']} ofert  {s['message'] or ''}")
    for o in sorted(feed["offers"], key=lambda o: (o["market"], o["price"] + o["shipping"])):
        print(f"    {o['market']} {o['shop']:<14} {o['price'] + o['shipping']:>9.2f} {o['currency']}  {o['color'] or '?':<9} "
              f"{o['availability']:<12} {o['seller']:<14} {o['url'][:90]}")
    for market in ("UK", "PL"):
        offers = [o for o in feed["offers"] if o["market"] == market and o["availability"] != "out_of_stock"]
        if offers:
            best = min(offers, key=lambda o: o["price"] + o["shipping"])
            print(f"  najniższa {market}: {best['price'] + best['shipping']:.2f} {best['currency']} – {best['shop']} ({best['color'] or '?'})")


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--config", default=str(Path(__file__).with_name("config.toml")))
    ap.add_argument("--out-dir", default=None, help="katalog wynikowy (pliki wg [[variants]].output); domyślnie public")
    ap.add_argument("--out", default=None, help="(zgodność wsteczna) ścieżka prices.json – pliki trafią do jej katalogu")
    ap.add_argument("--only", help="uruchom tylko ten sklep (nazwa z config.toml) – do testów")
    ap.add_argument("--variant", help="uruchom tylko ten wariant (id albo pojemność, np. 512) – do testów")
    args = ap.parse_args(argv)

    try:
        cfg = tomllib.loads(Path(args.config).read_text(encoding="utf-8"))
        validate_config(cfg)
    except (OSError, tomllib.TOMLDecodeError, ValueError) as e:
        print(f"Błąd konfiguracji: {e}", file=sys.stderr)
        return 2
    if args.only:
        cfg["shops"] = [s for s in cfg["shops"] if s["name"].lower() == args.only.lower()]

    d = cfg.get("defaults", {})
    ctx = Context(
        http=Http(user_agent=d.get("user_agent", "CenyiPhoneBot/1.0"), timeout=float(d.get("timeout_seconds", 25)),
                  delay_seconds=float(d.get("request_delay_seconds", 4))),
        now=datetime.now(timezone.utc),
        env=dict(os.environ),
        max_age_hours=float(d.get("max_source_age_hours", 48)),
    )
    out_dir = Path(args.out_dir) if args.out_dir else (Path(args.out).parent if args.out else Path("public"))
    out_dir.mkdir(parents=True, exist_ok=True)
    selected = [v for v in variants(cfg)
                if not args.variant or args.variant in (v["id"], str(v["storage_gb"]))]
    if not selected:
        print(f"Nie ma wariantu {args.variant}", file=sys.stderr)
        return 2
    for variant in selected:
        feed = build_feed(cfg, ctx, variant)
        out = out_dir / variant["output"]
        tmp = out.with_suffix(".tmp")
        tmp.write_text(json.dumps(feed, ensure_ascii=False, indent=1), encoding="utf-8")
        tmp.replace(out)
        print_summary(feed, variant["output"])
    return 0


if __name__ == "__main__":
    sys.exit(main())
