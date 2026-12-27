"""Testy agregatora na syntetycznych danych (bez sieci): python -m unittest discover -s backend/tests"""
from __future__ import annotations

import gzip
import io
import json
import sys
import urllib.error
import tomllib
import unittest
from datetime import datetime, timezone
from pathlib import Path

BACKEND = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(BACKEND))

import aggregator  # noqa: E402
from pricefeed.adapters import amazon_creators, apple_store, awin, keepa, merchant_feed, structured_data  # noqa: E402
from pricefeed.matching import evaluate, normalize_availability, parse_price, product_mismatch  # noqa: E402
from pricefeed.model import RawOffer, SourceError  # noqa: E402
from pricefeed import net  # noqa: E402
from pricefeed.net import Http, Response  # noqa: E402

FIX = Path(__file__).with_name("fixtures")
NOW = datetime(2026, 12, 18, 5, 0, tzinfo=timezone.utc)
CFG = tomllib.loads((BACKEND / "config.toml").read_text(encoding="utf-8"))
VARIANTS = {v["storage_gb"]: v for v in aggregator.variants(CFG)}
PRODUCT = aggregator.product_for(CFG, VARIANTS[256])
PRODUCT_512 = aggregator.product_for(CFG, VARIANTS[512])


def shop(name: str) -> dict:
    return next(s for s in CFG["shops"] if s["name"] == name)


def fx(name: str) -> bytes:
    return (FIX / name).read_bytes()


class FakeHttp:
    """Zamiast sieci: adres → (status, treść). Zlicza zapytania."""

    def __init__(self, routes: dict[str, bytes | int]):
        self.routes = routes
        self.calls: list[str] = []

    def _resp(self, url):
        self.calls.append(url)
        for prefix, val in self.routes.items():
            if url.startswith(prefix):
                if isinstance(val, int):
                    raise SourceError(f"HTTP {val} – odmowa dostępu")
                body = gzip.decompress(val) if val[:2] == b"\x1f\x8b" else val
                return Response(200, {"content-type": "text/html; charset=utf-8"}, body)
        raise SourceError("HTTP 404 – nie znaleziono")

    def get(self, url, **kw):
        return self._resp(url)

    def post_json(self, url, payload, headers=None):
        return self._resp(url)

    def robots_check(self, url):
        return "robots.txt sklepu nie pozwala automatom pobierać tej strony" if "/forbidden" in url else None


class MatchingTest(unittest.TestCase):
    def test_parse_price_formats(self):
        self.assertEqual(parse_price("1,299.00"), 1299.0)
        self.assertEqual(parse_price("6\u00a0799,00 zł"), 6799.0)
        self.assertEqual(parse_price("1.299,00"), 1299.0)
        self.assertEqual(parse_price("1299.00 GBP"), 1299.0)
        self.assertEqual(parse_price(1249), 1249.0)
        self.assertIsNone(parse_price("brak"))

    def test_availability(self):
        self.assertEqual(normalize_availability("https://schema.org/InStock"), "in_stock")
        self.assertEqual(normalize_availability("IN_STOCK_SCARCE"), "limited")
        self.assertEqual(normalize_availability("out_of_stock"), "out_of_stock")
        self.assertEqual(normalize_availability("PreOrder"), "preorder")
        self.assertEqual(normalize_availability("cokolwiek"), "unknown")

    def test_product_matching(self):
        ok = RawOffer("Apple iPhone 18 Pro Max 256GB Funkcje AI Błękit lodowca", 6799.0, "PLN", "https://a.pl/x")
        self.assertIsNone(product_mismatch(ok, PRODUCT))
        typo = RawOffer("Apple iPhone 18 Pro Max 256B Funkcje AI 6,9\" Błękit lodowca", 6799.0, "PLN", "https://a.pl/x")
        self.assertIsNone(product_mismatch(typo, PRODUCT))
        in_url = RawOffer("Apple iPhone 18 Pro Max Czarny", 6799.0, "PLN", "https://www.x-kom.pl/p/1-apple-iphone-18-pro-max-256gb-czarny.html")
        self.assertIsNone(product_mismatch(in_url, PRODUCT))
        for bad in [
            "Apple iPhone 18 Pro 256GB",                       # nie Max
            "Apple iPhone 18 Pro Max 512GB",                   # inna pojemność
            "Apple iPhone 18 Pro Max 256GB odnowiony",
            "Etui do iPhone 18 Pro Max 256GB",
            "Apple iPhone 18 Pro Max 256GB z abonamentem",
            "Apple iPhone 17 Pro Max 256GB",
        ]:
            self.assertIsNotNone(product_mismatch(RawOffer(bad, 6799.0, "PLN", "https://a.pl/x"), PRODUCT), bad)

    def test_product_matching_512(self):
        ok = RawOffer("Smartfon APPLE iPhone 18 Pro Max 5G 512GB 6.9\" 120Hz Burgund", 7799.0, "PLN",
                      "https://www.mediaexpert.pl/smartfony-i-zegarki/smartfony/smartfon-apple-iphone-18-pro-max-5g-burgundy-512gb")
        self.assertIsNone(product_mismatch(ok, PRODUCT_512))
        self.assertIsNotNone(product_mismatch(ok, PRODUCT))
        ram = RawOffer("Smartfon APPLE iPhone 18 Pro Max 5G 12 GB/ 512 GB Czarny", 7799.0, "PLN", "https://mediamarkt.pl/x")
        self.assertIsNone(product_mismatch(ram, PRODUCT_512))
        for bad in ["Apple iPhone 18 Pro Max 256GB Czarny", "Apple iPhone 18 Pro Max 1TB Czarny", "Apple iPhone 18 Pro 512GB Czarny"]:
            self.assertIsNotNone(product_mismatch(RawOffer(bad, 7799.0, "PLN", "https://a.pl/x"), PRODUCT_512), bad)
        # EAN wariantu 512 GB z config.toml rozstrzyga nawet przy skąpej nazwie
        by_ean = RawOffer("Apple iPhone Czarny", 7799.0, "PLN", "https://a.pl/x", gtin="195951411026")
        self.assertIsNone(product_mismatch(by_ean, PRODUCT_512))

    def test_evaluate_rejects_marketplace_and_contract(self):
        raw = RawOffer("Apple iPhone 18 Pro Max 256GB Czarny", 5999.0, "PLN", "https://mediamarkt.pl/x", seller="Deluxury")
        offer, reason = evaluate(raw, shop("MediaMarkt"), PRODUCT, "test", NOW, 48)
        self.assertIsNone(offer)
        self.assertIn("sprzedawca spoza listy", reason)
        # sklep bez domyślnego SIM-free wymaga potwierdzenia w nazwie oferty
        strict = shop("Currys") | {"sim_free_by_default": False}
        raw_uk = RawOffer("APPLE iPhone 18 Pro Max - 256 GB, Black", 1249.0, "GBP", "https://www.currys.co.uk/x", seller="Currys")
        offer, reason = evaluate(raw_uk, strict, PRODUCT, "test", NOW, 48)
        self.assertIsNone(offer)
        self.assertIn("SIM-free", reason)
        offer, reason = evaluate(RawOffer("APPLE iPhone 18 Pro Max - 256 GB, Black SIM-free", 1249.0, "GBP", "https://www.currys.co.uk/x", seller="Currys"),
                                 strict, PRODUCT, "test", NOW, 48)
        self.assertIsNotNone(offer, reason)
        self.assertEqual(offer.color, "Black")


class AdapterTest(unittest.TestCase):
    def test_jsonld_first_party(self):
        offers = structured_data.parse_page(fx("jsonld_firstparty.html").decode(), "https://www.x-kom.pl/p/1")
        self.assertEqual(len(offers), 1)
        o = offers[0]
        self.assertEqual((o.price, o.currency, o.seller, o.availability, o.condition), (6599.0, "PLN", "x-kom", "in_stock", "new"))
        self.assertEqual(o.gtin, "0195951410999")

    def test_jsonld_marketplace_seller_from_text(self):
        offers = structured_data.parse_page(fx("jsonld_marketplace.html").decode(), "https://mediamarkt.pl/pl/product/_x.html")
        self.assertEqual(offers[0].seller, "Deluxury")
        offer, reason = evaluate(offers[0], shop("MediaMarkt"), PRODUCT, "structured-data", NOW, 48)
        self.assertIsNone(offer)

    def test_jsonld_aggregate_offer_is_not_trusted(self):
        offers = structured_data.parse_page(fx("jsonld_aggregate.html").decode(), "https://www.morele.net/x-256gb.html")
        self.assertIn("aggregate_offer", offers[0].flags)
        offer, reason = evaluate(offers[0], shop("iDream"), PRODUCT, "structured-data", NOW, 48)  # nawet przy assume_shop
        self.assertIsNone(offer)
        self.assertIn("AggregateOffer", reason)

    def test_microdata_fallback(self):
        offers = structured_data.parse_page(fx("microdata_uk.html").decode(), "https://www.johnlewis.com/x-256gb/p1")
        self.assertEqual((offers[0].price, offers[0].currency, offers[0].availability), (1279.0, "GBP", "in_stock"))

    def test_awin_csv(self):
        raw = awin.parse_csv(fx("awin_currys.csv").decode(), {"1599"})
        self.assertEqual(len(raw), 4)   # Samsung odfiltrowany wstępnie
        accepted = [evaluate(r, shop("Currys"), PRODUCT, "awin-feed", NOW, 48)[0] for r in raw]
        accepted = [a for a in accepted if a]
        self.assertEqual(len(accepted), 1)
        self.assertEqual(accepted[0].price, 1249.0)
        self.assertEqual(accepted[0].url, "https://www.currys.co.uk/products/apple-iphone-18-pro-max-256-gb-glacier-10310316.html")

    def test_google_feed_sale_price_window(self):
        raw = merchant_feed.parse_google(fx("google_feed.xml"), NOW)
        self.assertEqual(raw[0].price, 6449.0)        # promocja aktywna w grudniu
        self.assertEqual(raw[0].shipping, 0.0)
        self.assertEqual(raw[1].price, 6799.0)        # promocja z listopada już nie obowiązuje
        self.assertEqual(raw[1].availability, "out_of_stock")

    def test_ceneo_feed(self):
        raw = merchant_feed.parse_ceneo(fx("ceneo_feed.xml"))
        good = [evaluate(r, shop("Morele") | {"seller_missing": "assume_shop"}, PRODUCT, "merchant-feed", NOW, 48)[0] for r in raw]
        good = [g for g in good if g]
        self.assertEqual(len(good), 1)
        self.assertEqual((good[0].price, good[0].color), (6699.0, "Burgund"))

    def test_creators_api_only_amazon_as_seller(self):
        raw = amazon_creators.parse_response(json.loads(fx("creators_getitems.json")), "www.amazon.co.uk")
        self.assertEqual(len(raw), 2)
        results = [evaluate(r, shop("Amazon UK"), PRODUCT, "amazon-creators-api", NOW, 48) for r in raw]
        accepted = [o for o, _ in results if o]
        self.assertEqual(len(accepted), 1)
        self.assertEqual(accepted[0].price, 1239.0)
        self.assertEqual(accepted[0].url, "https://www.amazon.co.uk/dp/B0TESTASIN")
        self.assertEqual(accepted[0].color, "Glacier")

    def test_apple_store_variant_list(self):
        raw = apple_store.parse_variants(fx("apple_buy.html").decode(), "https://www.apple.com/uk/shop/buy-iphone/iphone-18-pro", "GBP")
        self.assertEqual(len(raw), 6)
        accepted = [o for o in (evaluate(r, shop("Apple UK"), PRODUCT, "apple-store", NOW, 48)[0] for r in raw) if o]
        self.assertEqual(sorted((o.color, o.price) for o in accepted), [("Black", 1299.0), ("Silver", 1299.0)])
        self.assertTrue(all(o.seller == "Apple UK" and o.seller_verified for o in accepted))

    def test_keepa(self):
        raw = keepa.parse_response(json.loads(fx("keepa_product.json")), "www.amazon.co.uk")
        self.assertEqual(raw[0].price, 1249.0)
        self.assertEqual(raw[0].source_updated_at, datetime(2026, 12, 18, 3, 0, tzinfo=timezone.utc))
        offer, reason = evaluate(raw[0], shop("Amazon UK"), PRODUCT, "keepa-api", NOW, 48)
        self.assertIsNotNone(offer, reason)


class AggregatorTest(unittest.TestCase):
    def ctx(self, routes, env=None):
        return aggregator.Context(http=FakeHttp(routes), now=NOW, env=env or {}, max_age_hours=48)

    def test_end_to_end_feed(self):
        routes = {
            "https://www.x-kom.pl/": fx("jsonld_firstparty.html"),
            "https://mediamarkt.pl/": fx("jsonld_marketplace.html"),
            "https://www.johnlewis.com/": fx("microdata_uk.html"),
            "https://www.currys.co.uk/": 403,                       # blokada botów
            "https://awin.example/feed": gzip.compress(fx("awin_currys.csv")),
            "https://www.apple.com/": fx("apple_buy.html"),
            "https://www.euro.com.pl/": fx("jsonld_aggregate.html"),
        }
        ctx = self.ctx(routes, env={"AWIN_FEED_URL": "https://awin.example/feed"})
        feed = aggregator.build_feed(CFG, ctx)
        self.assertEqual(feed["schema"], 1)
        self.assertEqual(feed["product"], "iphone-18-pro-max-256")
        by_shop = {s["shop"]: s for s in feed["sources"]}
        self.assertEqual(by_shop["Amazon UK"]["status"], "disabled")       # brak ASIN/kluczy
        self.assertEqual(by_shop["x-kom"]["status"], "ok")
        self.assertEqual(by_shop["MediaMarkt"]["status"], "no_match")      # tylko marketplace
        self.assertEqual(by_shop["RTV Euro AGD"]["status"], "no_match")    # AggregateOffer
        self.assertEqual(by_shop["Apple UK"]["status"], "ok")
        self.assertEqual(by_shop["iSpot"]["status"], "error")              # strona nieosiągalna w teście
        self.assertEqual(by_shop["Media Expert"]["status"], "error")       # strona nieosiągalna w teście
        # Currys: feed Awin działa (pierwsza metoda), więc blokada stron nie ma znaczenia
        self.assertEqual(by_shop["Currys"]["status"], "ok")
        self.assertEqual(by_shop["Currys"]["method"], "awin-feed")
        # sekret nie wycieka do wyniku
        self.assertNotIn("awin.example", json.dumps(feed))
        offers = {o["shop"]: o for o in feed["offers"]}
        self.assertEqual(offers["x-kom"]["price"], 6599.0)
        self.assertTrue(offers["x-kom"]["sellerVerified"])
        self.assertEqual(offers["Currys"]["checkedAt"], "2026-12-18T05:00:00Z")
        device = {s["name"]: s for s in feed["device"]["shops"]}
        self.assertEqual(device["Currys"]["serverStatus"], "ok")
        self.assertNotIn("Apple UK", device)                                     # Apple czyta serwer (apple-store)
        self.assertEqual(device["MediaMarkt"]["sellerMissing"], "assume_shop")   # nadpisanie z metody
        self.assertEqual(device["Media Expert"]["serverStatus"], "error")        # → telefon spróbuje sam
        self.assertEqual(device["Morele"]["sellerMissing"], "reject")            # tylko jawny sprzedawca Morele
        self.assertEqual(device["iSpot"]["serverStatus"], "error")
        self.assertEqual(feed["device"]["product"]["storageGb"], 256)
        for o in feed["offers"]:
            for key in ("market", "shop", "seller", "sellerVerified", "price", "currency", "shipping", "availability",
                        "condition", "simFree", "contract", "url", "checkedAt", "source"):
                self.assertIn(key, o)

    def test_fallback_to_second_method_on_error(self):
        routes = {"https://awin.example/feed": 500, "https://www.currys.co.uk/": fx("microdata_uk.html")}
        cfg = {"product": PRODUCT, "shops": [shop("Currys")]}   # strona bez sprzedawcy → seller_missing metody = assume_shop
        feed = aggregator.build_feed(cfg, self.ctx(routes, env={"AWIN_FEED_URL": "https://awin.example/feed"}))
        src = feed["sources"][0]
        self.assertEqual(src["status"], "ok")
        self.assertEqual(src["method"], "structured-data")

    def test_feed_without_seller_is_rejected_by_default(self):
        csv_no_seller = fx("awin_currys.csv").decode().replace(",Currys,1599,", ",,1599,")
        routes = {"https://awin.example/feed": csv_no_seller.encode(), "https://www.currys.co.uk/": 403}
        cfg = {"product": PRODUCT, "shops": [shop("Currys")]}
        feed = aggregator.build_feed(cfg, self.ctx(routes, env={"AWIN_FEED_URL": "https://awin.example/feed"}))
        src = feed["sources"][0]
        self.assertEqual(src["status"], "no_match")
        self.assertIn("brak informacji o sprzedawcy", src["message"])

    def test_same_offers_on_several_pages_are_deduplicated(self):
        page = b"""<script type="application/ld+json">[
          {"@type":"Product","name":"Apple iPhone 18 Pro Max 256 GB Czarny","offers":{"@type":"Offer","price":"6799","priceCurrency":"PLN","availability":"InStock"}},
          {"@type":"Product","name":"Apple iPhone 18 Pro Max 256 GB Srebrny","offers":{"@type":"Offer","price":"6799","priceCurrency":"PLN","availability":"InStock"}}]</script>"""
        cfg = {"product": PRODUCT, "shops": [{"name": "MediaMarkt", "market": "PL", "seller_allow": ["MediaMarkt"],
               "sim_free_by_default": True, "methods": [{"type": "structured-data", "seller_missing": "assume_shop", "urls": [
                   "https://mediamarkt.pl/p/_apple-iphone-18-pro-max-256-gb-czarny-1.html",
                   "https://mediamarkt.pl/p/_apple-iphone-18-pro-max-256-gb-srebrny-2.html"]}]}]}
        feed = aggregator.build_feed(cfg, self.ctx({"https://mediamarkt.pl/": page}))
        self.assertEqual(len(feed["offers"]), 2)
        by_color = {o["color"]: o["url"] for o in feed["offers"]}
        self.assertIn("srebrny", by_color["Silver"])
        self.assertIn("czarny", by_color["Black"])

    def test_oleole_own_offers_only(self):
        def page(name, seller, price="6799", cond="NewCondition"):
            return json.dumps({"@type": "Product", "name": name, "offers": {
                "@type": "Offer", "priceCurrency": "PLN", "price": price, "availability": "http://schema.org/InStock",
                "itemCondition": "https://schema.org/" + cond, "seller": {"@type": "Organization", "name": seller}}})
        name = "Apple iPhone 18 Pro Max 256B Funkcje AI 6,9\" 120Hz 48Mpix Błękit lodowca"   # „256B" – literówka sklepu
        html = '<script type="application/ld+json">[' + ",".join([
            page(name, "OleOle"), page(name, "Obcy Sprzedawca", "6100"), page(name, "OleOle", "6120", "UsedCondition"),
        ]) + "]</script>"
        feed = aggregator.build_feed({"product": PRODUCT, "shops": [shop("OleOle")]},
                                     self.ctx({"https://www.oleole.pl/": html.encode()}))
        self.assertEqual({(o["price"], o["seller"], o["color"]) for o in feed["offers"]}, {(6799.0, "OleOle", "Glacier")})
        self.assertEqual(feed["sources"][0]["status"], "ok")

    def test_robots_disallow_reported(self):
        cfg = {"product": PRODUCT, "shops": [{"name": "Test", "market": "PL", "methods": [
            {"type": "structured-data", "urls": ["https://a.pl/forbidden/256gb"]}]}]}
        feed = aggregator.build_feed(cfg, self.ctx({}))
        self.assertEqual(feed["sources"][0]["status"], "error")
        self.assertIn("robots.txt", feed["sources"][0]["message"])

    def test_variant_keys_resolve_per_storage(self):
        m = {"type": "structured-data", "urls_256": ["a"], "urls_512": ["b"], "seller_missing": "assume_shop"}
        self.assertEqual(aggregator.resolve_method(m, 512, {256, 512}),
                         {"type": "structured-data", "urls": ["b"], "seller_missing": "assume_shop"})
        self.assertEqual(aggregator.resolve_method(m, 256, {256, 512})["urls"], ["a"])
        shared = {"type": "apple-store", "urls": ["https://www.apple.com/uk/shop/buy-iphone/iphone-18-pro"]}
        self.assertEqual(aggregator.resolve_method(shared, 512, {256, 512}), shared)
        self.assertNotIn("urls", aggregator.resolve_method({"type": "structured-data", "urls_256": ["a"]}, 512, {256, 512}))
        self.assertEqual([v["output"] for v in aggregator.variants(CFG)], ["prices.json", "prices-512.json"])
        for s in CFG["shops"]:
            for m in s["methods"]:
                if m["type"] == "structured-data":
                    self.assertIn("urls_256", m, s["name"])
                    self.assertIn("urls_512", m, s["name"])
                    self.assertNotIn("urls", m, s["name"])  # bez sufiksu trafiłby do obu wariantów

    def test_end_to_end_feed_512(self):
        ispot = b"""<script type="application/ld+json">{"@type":"Product","name":"Apple iPhone 18 Pro Max 512GB Czarny",
          "sku":"MJXT4HX/A","offers":{"@type":"Offer","price":7499,"priceCurrency":"PLN","availability":"https://schema.org/InStock"}}</script>"""
        routes = {"https://www.apple.com/": fx("apple_buy.html"), "https://ispot.pl/apple-iphone-18-pro-max-512gb-black": ispot}
        http = FakeHttp(routes)
        feed = aggregator.build_feed(CFG, aggregator.Context(http=http, now=NOW, env={}, max_age_hours=48), VARIANTS[512])
        self.assertEqual(feed["product"], "iphone-18-pro-max-512")
        offers = {o["shop"]: o for o in feed["offers"]}
        self.assertEqual(offers["Apple UK"]["price"], 1499.0)                 # tylko Pro Max 512 GB ze strony Apple
        self.assertEqual(offers["Apple UK"]["color"], "Glacier")
        self.assertEqual(offers["iSpot"]["price"], 7499.0)
        self.assertEqual(sum(1 for o in feed["offers"] if o["shop"] == "Apple UK"), 1)
        self.assertEqual(feed["device"]["product"]["storageGb"], 512)
        self.assertIn("195951411026", feed["device"]["product"]["gtins"])
        device = {s["name"]: s for s in feed["device"]["shops"]}
        self.assertTrue(all("512" in u for s in device.values() for u in s["urls"]))
        # żadna strona wariantu 256 GB nie była pobierana
        self.assertFalse([u for u in http.calls if "256" in u and "apple.com" not in u])

    def test_config_validation(self):
        aggregator.validate_config(CFG)
        with self.assertRaises(ValueError):
            aggregator.validate_config({"product": PRODUCT, "shops": [{"name": "X", "market": "DE", "methods": []}]})
        with self.assertRaises(ValueError):
            aggregator.validate_config({"product": PRODUCT, "shops": [{"name": "X", "market": "PL", "methods": [{"type": "scraper"}]}]})


class _FakeUrlResponse:
    def __init__(self, body: bytes):
        self._body = body
        self.status = 200
        self.headers = {"content-type": "text/html; charset=utf-8"}

    def read(self, n=-1):
        return self._body

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False


class HttpPolicyTest(unittest.TestCase):
    """Prawdziwa klasa Http z podmienionym urlopen: robots.txt wg RFC 9309, pamięć odmów, pamięć podręczna."""

    def setUp(self):
        self.calls: list[str] = []
        self.answers: dict[str, int | bytes] = {}
        self._orig = net.urllib.request.urlopen

        def fake_urlopen(req, timeout=None):
            url = req.full_url
            self.calls.append(url)
            for prefix, val in self.answers.items():
                if url.startswith(prefix):
                    if isinstance(val, int):
                        raise urllib.error.HTTPError(url, val, "x", {}, io.BytesIO(b""))
                    return _FakeUrlResponse(val)
            raise urllib.error.HTTPError(url, 404, "x", {}, io.BytesIO(b""))

        net.urllib.request.urlopen = fake_urlopen
        self.http = Http(user_agent="CenyiPhoneBot/test", delay_seconds=0)

    def tearDown(self):
        net.urllib.request.urlopen = self._orig

    def test_robots_403_means_no_rules_and_refusal_stops_further_requests(self):
        self.answers = {"https://shop.pl/": 403}
        self.assertIsNone(self.http.robots_check("https://shop.pl/p/1"))      # RFC 9309: 4xx = brak ograniczeń
        with self.assertRaises(SourceError):
            self.http.get("https://shop.pl/p/1", polite=True)                 # strona też 403 → zapamiętane
        with self.assertRaises(SourceError) as e:
            self.http.get("https://shop.pl/p/2", polite=True)                 # bez kolejnego zapytania
        self.assertIn("403", str(e.exception))
        self.assertEqual(self.calls, ["https://shop.pl/robots.txt", "https://shop.pl/p/1"])

    def test_robots_unreachable_blocks(self):
        self.answers = {"https://down.pl/": 503}
        self.assertIn("nieosiągalny", self.http.robots_check("https://down.pl/p/1"))
        self.answers = {"https://slow.pl/": 429}
        self.assertIsNotNone(self.http.robots_check("https://slow.pl/p/1"))

    def test_robots_rules_are_respected(self):
        self.answers = {"https://ok.pl/robots.txt": b"User-agent: *\nDisallow: /koszyk\n"}
        self.assertIsNone(self.http.robots_check("https://ok.pl/p/1"))
        self.assertIsNotNone(self.http.robots_check("https://ok.pl/koszyk/1"))

    def test_same_page_is_fetched_once_per_run(self):
        self.answers = {"https://www.apple.com/": b"<html>ok</html>"}
        a = self.http.get("https://www.apple.com/uk/shop/buy-iphone/iphone-18-pro", polite=True)
        b = self.http.get("https://www.apple.com/uk/shop/buy-iphone/iphone-18-pro", polite=True)
        self.assertEqual(a.body, b.body)
        self.assertEqual(len(self.calls), 1)


if __name__ == "__main__":
    unittest.main()
