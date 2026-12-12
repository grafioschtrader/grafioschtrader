"""Rate-limited downloads for the sector probe. Only public instrument identifiers may reach these clients."""

from __future__ import annotations

import hashlib
import json
import re
import ssl
import time
from collections import Counter
from dataclasses import dataclass
from http.client import HTTPException
from http.cookiejar import CookieJar
from pathlib import Path
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlsplit
from urllib.request import (
    HTTPCookieProcessor,
    HTTPRedirectHandler,
    HTTPSHandler,
    Request,
    build_opener,
)

from .identity import EquityIndex, valid_isin
from .inventory import Security

AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"
FINDB = "https://api.github.com/repos/JerBouma/FinanceDatabase"
YAHOO = "https://query2.finance.yahoo.com"
MAX_BYTES = 20 * 1024 * 1024


class SameHostRedirect(HTTPRedirectHandler):
    """Keep credentials and cookies on the provider's HTTPS host."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):
        target = urlsplit(newurl)
        if target.scheme != "https" or target.netloc != req.host:
            return None
        return super().redirect_request(req, fp, code, msg, headers, newurl)


class Source:
    """One sequential request stream per provider. Cache by public path, never by token or crumb."""

    def __init__(self, cache: Path, name: str, delay: float):
        self.cache = cache / name
        self.cache.mkdir(parents=True, exist_ok=True)
        self.name = name
        self.delay = delay
        self.requests = self.cached = 0
        self.errors = Counter()
        self.stopped = False
        self.next_request = 0
        self.cookies = CookieJar()
        self.crumb = ""
        context = ssl.create_default_context()
        if hasattr(ssl, "VERIFY_X509_PARTIAL_CHAIN"):
            context.verify_flags |= ssl.VERIFY_X509_PARTIAL_CHAIN
        self.client = build_opener(HTTPSHandler(context=context), SameHostRedirect(), HTTPCookieProcessor(self.cookies))

    def request(self, url: str, limit: int = MAX_BYTES) -> bytes:
        """Count attempts including cookie renewal and stop on rate limiting."""
        time.sleep(max(0, self.next_request - time.monotonic()))
        self.requests += 1
        try:
            with self.client.open(Request(url, headers={"User-Agent": AGENT}), timeout=25) as response:
                data = response.read(limit + 1)
                if len(data) > limit:
                    raise ValueError("oversize")
                return data
        finally:
            self.next_request = time.monotonic() + self.delay

    def yahoo(self, url: str) -> bytes:
        """YahooFundamentalConnector renews the crumb once after HTTP 401."""
        for attempt in range(2):
            if not self.crumb:
                self.cookies.clear()
                try:
                    self.request("https://fc.yahoo.com/")
                except HTTPError as exc:
                    if exc.code != 404:
                        raise
                self.crumb = self.request("https://query1.finance.yahoo.com/v1/test/getcrumb").decode().strip()
                if not self.crumb or "<" in self.crumb:
                    self.stopped = True
                    raise ValueError("crumb")
            try:
                return self.request(url + "&crumb=" + quote(self.crumb, safe=""))
            except HTTPError as exc:
                if exc.code != 401 or attempt:
                    raise
                self.crumb = ""

    def fetch(self, url: str, token: str = "") -> tuple[bytes, str]:
        """Return bytes and outcome. HTTP exceptions can contain credentials, so retain only their status."""
        key = hashlib.sha256(url.encode()).hexdigest()
        path = self.cache / key
        if self.stopped:
            return b"", "SKIPPED"
        if path.exists():
            self.cached += 1
            return path.read_bytes(), "OK"
        try:
            if self.name == "YAHOO":
                body = self.yahoo(url)
            else:
                body = self.request(url + ("?token=" + quote(token, safe="") if token else ""))
            if self.name in ("YAHOO", "EULERPOOL"):
                json.loads(body)
            if body:
                path.write_bytes(body)
                return body, "OK"
            reason = "EMPTY"
        except HTTPError as exc:
            reason = "REFUSED" if self.name == "EULERPOOL" and not token and exc.code == 401 else f"HTTP_{exc.code}"
            if exc.code == 429 or (exc.code in (401, 403) and (token or self.name == "YAHOO")):
                self.stopped = True
        except (URLError, OSError, ValueError, HTTPException) as exc:
            reason = type(exc).__name__
        self.errors[reason] += 1
        return b"", reason


def snapshot(source: Source, revision: str | None) -> tuple[str, list[Path]]:
    """Pin the manifest and all equity files to one commit. Check the Git blob id even on a cache hit."""
    if not revision:
        revision = json.loads(source.request(FINDB + "/commits/main"))["sha"]
    if not re.fullmatch("[0-9a-f]{40}", revision):
        raise ValueError("Expected a full FinanceDatabase commit SHA")
    directory = source.cache / revision
    directory.mkdir(exist_ok=True)
    manifest = directory / "manifest.json"
    if not manifest.exists():
        manifest.write_bytes(source.request(f"{FINDB}/contents/database/equities?ref={revision}"))
    paths = []
    for item in json.loads(manifest.read_bytes()):
        name = item["name"]
        if not re.fullmatch(r"[\w.-]+\.csv", name):
            continue
        path = directory / name
        if path.is_file() and valid_blob(path.read_bytes(), item["sha"]):
            source.cached += 1
        else:
            url = f"https://raw.githubusercontent.com/JerBouma/FinanceDatabase/{revision}/database/equities/{name}"
            body = source.request(url)
            if not valid_blob(body, item["sha"]):
                raise ValueError(f"Wrong FinanceDatabase blob for {name}")
            path.write_bytes(body)
        paths.append(path)
    if not paths:
        raise ValueError("Empty FinanceDatabase snapshot")
    return revision, paths


def valid_blob(body: bytes, sha: str) -> bool:
    """GitHub's contents API gives the SHA-1 of the blob, including the Git header."""
    return hashlib.sha1(f"blob {len(body)}\0".encode() + body).hexdigest() == sha


# FundamentalFeedSupport.YAHOO_SUFFIX. The second map is only for reproducing the old probe.
YAHOO_SUFFIX = {
    "XNAS": "",
    "XNYS": "",
    "XASE": "",
    "ARCX": "",
    "BATS": "",
    "XSWX": ".SW",
    "XETR": ".DE",
    "XFRA": ".F",
    "XMUN": ".MU",
    "XPAR": ".PA",
    "XLON": ".L",
    "XVIE": ".VI",
    "XMIL": ".MI",
    "XMAD": ".MC",
    "XTKS": ".T",
    "XTSE": ".TO",
    "XTSX": ".V",
    "XWAR": ".WA",
    "XASX": ".AX",
    "XSTO": ".ST",
    "XNZE": ".NZ",
    "XKRX": ".KS",
    "XOSL": ".OL",
    "XCSE": ".CO",
    "XHEL": ".HE",
    "XAMS": ".AS",
    "XBRU": ".BR",
    "XLIS": ".LS",
    "BIVA": ".MX",
    "XMEX": ".MX",
}
LEGACY_SUFFIX = {
    **{k: v for k, v in YAHOO_SUFFIX.items() if k not in ("XMUN", "XVIE", "BIVA")},
    "XSWM": ".SW",
    "XVTX": ".SW",
    "XSTU": ".SG",
    "XICE": ".IC",
    "XWBO": ".VI",
    "XPRA": ".PR",
    "XBUD": ".BD",
    "XATH": ".AT",
    "XHKG": ".HK",
    "XSES": ".SI",
    "XTAI": ".TW",
    "XBOM": ".BO",
    "XNSE": ".NS",
    "XJSE": ".JO",
    "BVMF": ".SA",
    "XSGO": ".SN",
    "XBUE": ".BA",
    "XTAE": ".TA",
}


def yahoo_symbol_for(sec: Security) -> str:
    """Match YahooFundamentalConnector.symbol, including unknown MICs and blank tickers."""
    return (
        sec.intra or sec.udf or (sec.ticker + YAHOO_SUFFIX[sec.mic] if sec.ticker and sec.mic in YAHOO_SUFFIX else "")
    )


def issuer_url(sec: Security) -> tuple[str, str]:
    """Only extract an identifier from productLink. No URL or arbitrary path from GT is fetched."""
    try:
        link = urlsplit(sec.product)
    except ValueError:
        return "", ""
    if link.hostname == "www.ishares.com":
        match = re.search(r"/produ(?:kte|cts)/(\d+)/", link.path)
        if match:
            return "ISHARES", (
                "https://www.blackrock.com/varnish-api/uk-retail01-product-data/product-data/api/v2/"
                "get-product-data?appType=PRODUCT_PAGE&appSubType=ISHARES&targetSite=ishares-ch&locale=en_CH"
                f"&portfolioId={match[1]}&component=holdings&userType=individual"
            )
    elif link.hostname in ("etf.dws.com", "etf.deutscheam.com", "etf.deutsche-am.com") and valid_isin(sec.isin):
        return "XTRACKERS", (
            "https://etf.deutsche-am.com/etfdata/export/CHE/ENG/excel/product/constituent/"
            + quote(sec.isin, safe="")
            + "/"
        )
    elif link.hostname == "www.ssga.com" and sec.isin.startswith("US") and re.fullmatch("[A-Z0-9.-]+", sec.ticker):
        return "SPDR", (
            "https://www.ssga.com/library-content/products/fund-data/etfs/us/"
            f"holdings-daily-us-en-{sec.ticker.lower()}.xlsx"
        )
    return "", ""


def ishares_replication(source: Source, url: str) -> str:
    """Use the CH product's actual Product Structure field, never a keyword in its marketing text."""
    body, _ = source.fetch(url.replace("component=holdings", "component=keyFundFacts"))
    if body:
        try:
            data = json.loads(body)
            if f"portfolioId={data['productId']}&" in url:
                containers = data["componentsByNameMap"]["keyFundFacts"]["containersByNameMap"]
                facts = containers["default"]["dataPointsByNameMap"]
                method = facts["productStructure"]["value"].upper()
                if method in ("PHYSICAL", "SYNTHETIC"):
                    return method
        except (KeyError, ValueError, TypeError, AttributeError):
            pass
    return "UNKNOWN"


def eulerpool_url(sec: Security, dataset: str) -> str:
    path = "equity" if dataset == "profile" else "etf"
    return f"https://api.eulerpool.com/api/1/{path}/{dataset}/{quote(sec.isin, safe='')}"


def yahoo_summary(symbol: str) -> str:
    return f"{YAHOO}/v10/finance/quoteSummary/{quote(symbol, safe='')}?modules=assetProfile,topHoldings"


def legacy_symbol(source: Source, sec: Security) -> tuple[str, str]:
    """Search is measured separately. Its answer may never decide the sector."""
    if sec.history:
        return sec.history, "HISTORY"
    if sec.ticker and sec.mic in LEGACY_SUFFIX:
        return sec.ticker + LEGACY_SUFFIX[sec.mic], "DERIVED"
    if not sec.isin:
        return "", "NO_SYMBOL"
    body, status = source.fetch(f"{YAHOO}/v1/finance/search?q={quote(sec.isin, safe='')}&quotesCount=6&newsCount=0")
    if body:
        for row in json.loads(body).get("quotes") or []:
            if row.get("symbol"):
                confirmed = row["symbol"] == yahoo_symbol_for(sec)
                return row["symbol"], "SEARCH_CONFIRMED" if confirmed else "SEARCH_UNCONFIRMED"
    return "", "SEARCH_EMPTY" if body else status


@dataclass
class Download:
    security: Security
    source: str
    dataset: str
    body: bytes
    status: str
    symbol: str = ""
    method: str = ""
    replication: str = "UNKNOWN"


def yahoo_sample(securities: list[Security], index: EquityIndex, per_group: int = 2) -> list[Security]:
    """All funds and unresolved stocks plus a reproducible sample of FinDB hits by exchange and sector."""
    groups = Counter()
    selected = []
    for sec in securities:
        if sec.kind == "EQUITY":
            item, _ = index.resolve(valid_isin(sec.isin), sec.mic, sec.ticker)
            if item and item.sector:
                key = sec.mic, item.sector
                groups[key] += 1
                if groups[key] > per_group:
                    continue
        selected.append(sec)
    return selected


def download(source: Source, securities: list[Security], token: str = "") -> list[Download]:
    """Run a provider serially, including blocked funds for the measurement of the coverage lost to proxies."""
    answers = []
    for sec in securities:
        if sec.private or sec.kind not in ("EQUITY", "FUND"):
            continue
        if source.name == "YAHOO":
            symbol = yahoo_symbol_for(sec)
            old, method = legacy_symbol(source, sec)
            response = source.fetch(yahoo_summary(symbol)) if symbol else (b"", "NO_SYMBOL")
            answers.append(Download(sec, source.name, "current", *response, symbol))
            if old != symbol:
                response = source.fetch(yahoo_summary(old)) if old else (b"", "NO_SYMBOL")
            answers.append(Download(sec, source.name, "legacy", *response, old, method))
        elif source.name == "EULERPOOL" and valid_isin(sec.isin):
            for dataset in ("holdings", "sectors") if sec.kind == "FUND" else ("profile",):
                answers.append(Download(sec, source.name, dataset, *source.fetch(eulerpool_url(sec, dataset), token)))
        elif sec.kind == "FUND":
            name, url = issuer_url(sec)
            if name == source.name:
                result = Download(sec, name, "holdings", *source.fetch(url))
                if name == "ISHARES":
                    result.replication = ishares_replication(source, url)
                answers.append(result)
    return answers
