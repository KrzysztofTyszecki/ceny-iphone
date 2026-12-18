"""HTTP (stdlib) z limitem rozmiaru, gzip, uprzejmym tempem i obsługą robots.txt."""
from __future__ import annotations

import gzip
import json
import time
import urllib.error
import urllib.request
import urllib.robotparser
from dataclasses import dataclass, field
from urllib.parse import urlsplit

from .model import SourceError

MAX_BYTES = 80 * 1024 * 1024  # feedy produktowe bywają duże


@dataclass
class Response:
    status: int
    headers: dict
    body: bytes

    def text(self) -> str:
        charset = "utf-8"
        ctype = self.headers.get("content-type", "")
        if "charset=" in ctype:
            charset = ctype.split("charset=", 1)[1].split(";")[0].strip() or "utf-8"
        return self.body.decode(charset, errors="replace")

    def json(self):
        return json.loads(self.text())


@dataclass
class Http:
    user_agent: str
    timeout: float = 25.0
    delay_seconds: float = 4.0
    _last_hit: dict = field(default_factory=dict)
    _robots: dict = field(default_factory=dict)

    # ------------------------------------------------------------------ podstawowe żądanie
    def request(self, url: str, method: str = "GET", headers: dict | None = None, data: bytes | None = None,
                polite: bool = False, max_bytes: int = MAX_BYTES) -> Response:
        if polite:
            self._wait_turn(url)
        h = {"User-Agent": self.user_agent, "Accept-Encoding": "gzip"}
        h.update(headers or {})
        req = urllib.request.Request(url, data=data, method=method, headers=h)
        try:
            with urllib.request.urlopen(req, timeout=self.timeout) as r:
                body = r.read(max_bytes + 1)
                status = r.status
                resp_headers = {k.lower(): v for k, v in r.headers.items()}
        except urllib.error.HTTPError as e:
            raise SourceError(_http_message(e.code)) from None
        except urllib.error.URLError as e:
            raise SourceError(f"błąd sieci: {e.reason}") from None
        except TimeoutError:
            raise SourceError("przekroczono czas oczekiwania") from None
        if len(body) > max_bytes:
            raise SourceError("odpowiedź za duża")
        if resp_headers.get("content-encoding", "").lower() == "gzip" or body[:2] == b"\x1f\x8b":
            try:
                body = gzip.decompress(body)
            except OSError as e:
                raise SourceError(f"uszkodzone dane gzip: {e}") from None
        return Response(status, resp_headers, body)

    def get(self, url: str, **kw) -> Response:
        return self.request(url, "GET", **kw)

    def post_json(self, url: str, payload: dict, headers: dict | None = None) -> Response:
        h = {"Content-Type": "application/json", "Accept": "application/json"}
        h.update(headers or {})
        return self.request(url, "POST", headers=h, data=json.dumps(payload).encode())

    # ------------------------------------------------------------------ uprzejmość
    def _wait_turn(self, url: str) -> None:
        host = urlsplit(url).netloc
        last = self._last_hit.get(host)
        if last is not None:
            wait = self.delay_seconds - (time.monotonic() - last)
            if wait > 0:
                time.sleep(wait)
        self._last_hit[host] = time.monotonic()

    def robots_check(self, url: str) -> str | None:
        """None = wolno pobrać; inaczej powód. Ostrożniej niż RFC 9309 (jak urllib.robotparser):
        404 i inne 4xx = brak ograniczeń; 401/403 (zwykle blokada automatów), 5xx i błąd sieci = nie pobieramy."""
        parts = urlsplit(url)
        base = f"{parts.scheme}://{parts.netloc}"
        entry = self._robots.get(base)
        if entry is None:
            parser = urllib.robotparser.RobotFileParser()
            failure = None
            try:
                resp = self.request(base + "/robots.txt", polite=True, max_bytes=2 * 1024 * 1024)
                parser.parse(resp.text().splitlines())
            except SourceError as e:
                msg = str(e)
                if "HTTP 4" in msg and "HTTP 401" not in msg and "HTTP 403" not in msg:
                    parser.allow_all = True
                else:
                    parser.disallow_all = True
                    failure = f"sklep blokuje automat z tego serwera – robots.txt niedostępny ({msg})"
            entry = (parser, failure)
            self._robots[base] = entry
        parser, failure = entry
        if parser.can_fetch(self.user_agent, url):
            return None
        return failure or "robots.txt sklepu nie pozwala automatom pobierać tej strony"


def _http_message(code: int) -> str:
    if code in (401, 403):
        return f"HTTP {code} – odmowa dostępu (blokada botów lub brak uprawnień)"
    if code == 404:
        return "HTTP 404 – nie znaleziono (zmienił się adres produktu?)"
    if code == 429:
        return "HTTP 429 – zbyt wiele zapytań"
    return f"HTTP {code}"
