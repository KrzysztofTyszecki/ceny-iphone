#!/usr/bin/env python3
"""Diagnostyka strony produktu: co publikuje (JSON-LD, meta, ceny w skryptach) i co z tego odczyta agregator.

    python backend/tools/inspect_page.py URL [--shop "Apple UK"]
"""
from __future__ import annotations

import argparse
import json
import re
import sys
import tomllib
from datetime import datetime, timezone
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND))

import aggregator  # noqa: E402
from pricefeed.adapters.structured_data import _PageParser, parse_page  # noqa: E402
from pricefeed.matching import evaluate  # noqa: E402
from pricefeed.model import SourceError  # noqa: E402
from pricefeed.net import Http  # noqa: E402


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("url")
    ap.add_argument("--shop")
    a = ap.parse_args()
    cfg = tomllib.loads((BACKEND / "config.toml").read_text(encoding="utf-8"))
    http = Http(user_agent=cfg["defaults"]["user_agent"], timeout=30)
    print("robots:", http.robots_check(a.url) or "OK")
    try:
        resp = http.get(a.url, headers={"Accept": "text/html", "Accept-Language": "en-GB,en;q=0.9"}, max_bytes=10 * 1024 * 1024)
    except SourceError as e:
        print("BŁĄD:", e)
        return 1
    html = resp.text()
    print(f"HTTP {resp.status}, {len(html)} znaków")
    p = _PageParser()
    p.feed(html)
    print(f"\n== JSON-LD: {len(p.ld_blocks)} bloków")
    for i, b in enumerate(p.ld_blocks):
        print(f"-- blok {i}: {b.strip()[:2500]}")
    print("\n== meta z ceną:", {k: v for k, v in p.meta.items() if "price" in k or "title" in k})
    print("== itemprop:", {k: v for k, v in list(p.itemprops.items())[:20]})
    print("\n== fragmenty skryptów z cenami (maks. 25):")
    for m in list(re.finditer(r'.{0,160}(?:"(?:price|fullPrice|currentPrice|amount|priceValue|displayPrice)"\s*:).{0,220}', html))[:25]:
        print("  …", re.sub(r"\s+", " ", m.group(0)))
    print("\n== wystąpienia 'Pro Max' w pobliżu '£' (maks. 15):")
    for m in list(re.finditer(r".{0,120}Pro Max.{0,120}", html))[:200]:
        if "£" in m.group(0) or "1299" in m.group(0) or "1,299" in m.group(0):
            print("  …", re.sub(r"\s+", " ", m.group(0)))
    raws = parse_page(html, a.url)
    print(f"\n== odczytane oferty: {len(raws)}")
    shop = next((s for s in cfg["shops"] if a.shop and s["name"].lower() == a.shop.lower()), None)
    for r in raws:
        line = f"  {r.title!r} {r.price} {r.currency} seller={r.seller} avail={r.availability} cond={r.condition} agg={'aggregate_offer' in r.flags}"
        if shop:
            sd = next((m for m in shop["methods"] if m["type"] == "structured-data"), {})
            eff = shop | {k: sd[k] for k in ("seller_missing", "seller_allow", "sim_free_by_default") if k in sd}
            verdicts = []
            for variant in aggregator.variants(cfg):
                offer, reason = evaluate(r, eff, aggregator.product_for(cfg, variant), "inspect", datetime.now(timezone.utc), 48)
                verdicts.append(f"{variant['storage_gb']} GB: " + ("PRZYJĘTA" if offer else f"odrzucona ({reason})"))
            line += "  → " + "; ".join(verdicts)
        print(line)
    return 0


if __name__ == "__main__":
    sys.exit(main())
