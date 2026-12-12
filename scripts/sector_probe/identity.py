"""FinanceDatabase identities and the provider vocabulary used to measure classified coverage."""

from __future__ import annotations

import csv
import re
from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path

# Yahoo-format exchange suffixes observed in the per-market FinanceDatabase equity files.
# Remove a suffix only on the corresponding MIC, before comparing complete share-class symbols.
SUFFIX = dict(
    item.split(":")
    for item in """
XAMS:AS XASX:AX ASEX:AT XBER:BE XBRU:BR XBOM:BO XBUD:BD XBUE:BA XBOG:CL XCAI:CA XCNQ:CN XCSE:CO XDFM:AE DSMD:QA
XDUS:DU XSWX:SW XFRA:F XETR:DE XHAM:HM XHAN:HA XHEL:HE XHKG:HK XICE:IC XDUB:IR XIST:IS XIDX:JK XJSE:JO XJPX:T
XKLS:KL XKOS:KQ XKRX:KS XKUW:KW XLIS:LS XLON:L XMAD:MC MISX:ME XMEX:MX XMIL:MI XMUN:MU XNSE:NS XNZE:NZ XOSL:OL
XPAR:PA XPRA:PR BVMF:SA XSAU:SR XSES:SI XBKK:BK XSGO:SN XSHG:SS XSHE:SZ XSTO:ST XSTU:SG XTAI:TW XTAE:TA XTSE:TO
ROCO:TWO XTSX:V XWBO:VI XWAR:WA
""".split()
)

# Prefix set of grafioschtrader.validation.ISINValidator, including the supranational codes.
PREFIXES = set(
    """
AD AE AF AG AI AL AM AO AQ AR AS AT AU AW AX AZ BA BB BD BE BF BG BH BI BJ BL BM BN BO BQ BR BS BT BV BW BY BZ CA CC
CD CF CG CH CI CK CL CM CN CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG EH ER ES ET EU FI FJ FK FM FO FR GA GB
GD GE GF GG GH GI GL GM GN GP GQ GR GS GT GU GW GY HK HM HN HR HT HU ID IE IL IM IN IO IQ IR IS IT JE JM JO JP KE KG
KH KI KM KN KP KR KW KY KZ LA LB LC LI LK LR LS LT LU LV LY MA MC MD ME MF MG MH MK ML MM MN MO MP MQ MR MS MT MU MV
MW MX MY MZ NA NC NE NF NG NI NL NO NP NR NU NZ OM PA PE PF PG PH PK PL PM PN PR PS PT PW PY QA RE RO RS RU RW SA SB
SC SD SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TF TG TH TJ TK TL TM TN TO TR TT TV TW TZ UA UG UM US
UY UZ VA VC VE VG VI VN VU WF WS YE XC XS YT ZA ZM ZW
""".split()
)


def valid_isin(value: str) -> str:
    """Return a valid ISIN or the empty string. Expand letters before the Luhn check."""
    value = (value or "").upper().strip()
    if value[:2] not in PREFIXES or not re.fullmatch("[A-Z]{2}[A-Z0-9]{9}[0-9]", value):
        return ""
    digits = "".join(str(int(c, 36)) for c in value)
    total = sum(int(n) if i % 2 == 0 else 2 * int(n) - 9 * (int(n) >= 5) for i, n in enumerate(reversed(digits)))
    return value if total % 10 == 0 else ""


def normalize(symbol: str) -> str:
    """Never collapse different share classes such as BRK.A and BRK.B."""
    return symbol.strip().upper().replace("/", ".").replace("-", ".")


@dataclass(frozen=True)
class Equity:
    isin: str
    sector: str


class EquityIndex:
    """Retain all candidates, including rows without an assigned sector. Never break ties by file order."""

    def __init__(self, paths: list[Path], keys: set):
        self.isins = defaultdict(set)
        self.exact = defaultdict(set)
        self.listings = defaultdict(set)
        self.ambiguities = set()
        self.stats = Counter()
        for path in paths:
            with path.open(encoding="utf-8-sig", newline="") as file:
                for row in csv.DictReader(file):
                    self.add(row, keys)
        for kind, index in (("ISIN", self.isins), ("LISTING", self.listings)):
            for key, candidates in index.items():
                if conflict(candidates):
                    self.ambiguities.add((kind, str(key), describe(candidates)))

    def add(self, row: dict, keys: set) -> None:
        mic = row["mic"].strip().upper()
        symbol = row["symbol"].strip().upper()
        isin = valid_isin(row["isin"])
        sector = row["sector"].strip()
        if sector:
            keys.add(("FINDB", "sector", sector))
        self.stats["rows"] += 1
        self.stats["valid_isin"] += bool(isin)
        self.stats["sector"] += bool(sector)
        item = Equity(isin, sector)
        if isin:
            self.isins[isin].add(item)
        if mic and symbol:
            if mic in SUFFIX:
                symbol = symbol.removesuffix("." + SUFFIX[mic])
            self.exact[mic, symbol].add(item)
            self.listings[mic, normalize(symbol)].add(item)

    def resolve(self, isin: str, mic: str, ticker: str) -> tuple[Equity | None, str]:
        """An explicit contradictory listing blocks identification, even if the ISIN alone would match."""
        listing = (mic, normalize(ticker))
        candidates = self.listings.get(listing, set())
        if conflict(candidates) or any(c.isin and isin and c.isin != isin for c in candidates):
            reason = "AMBIGUOUS_LISTING" if conflict(candidates) else "ISIN_CONFLICT"
            self.ambiguities.add((reason, f"{mic}:{ticker} {isin}", describe(candidates)))
            return None, reason
        key = isin or next((c.isin for c in candidates if c.isin), "")
        canonical = self.isins.get(key, set())
        if conflict(canonical):
            return None, "AMBIGUOUS_ISIN"
        if not key and not (mic and listing[1]):
            return None, "NO_IDENTITY"
        sector = next((c.sector for c in canonical if c.sector), "")
        if not sector:
            sector = next((c.sector for c in candidates if c.sector), "")
        return Equity(key, sector), "ISIN" if canonical else "LISTING" if candidates else "NEW"


def conflict(items: set[Equity]) -> bool:
    return len({x.isin for x in items if x.isin}) > 1 or len({x.sector for x in items if x.sector}) > 1


def describe(items: set[Equity]) -> str:
    return " | ".join(sorted(f"{x.isin} {x.sector}" for x in items))


SECTORS = {
    "energy": "ENERGY",
    "materials": "MATERIALS",
    "basicmaterials": "MATERIALS",
    "industrials": "INDUSTRIALS",
    "consumerdiscretionary": "CONSUMER_CYCLICAL",
    "consumercyclical": "CONSUMER_CYCLICAL",
    "consumerstaples": "CONSUMER_DEFENSIVE",
    "consumerdefensive": "CONSUMER_DEFENSIVE",
    "healthcare": "HEALTH_CARE",
    "financialservices": "FINANCIALS",
    "financials": "FINANCIALS",
    "technology": "TECHNOLOGY",
    "informationtechnology": "TECHNOLOGY",
    "communication": "COMMUNICATION",
    "communicationservices": "COMMUNICATION",
    "utilities": "UTILITIES",
    "realestate": "REAL_ESTATE",
    "cashand/orderivatives": "NON_EQUITY",
    "cash&others": "NON_EQUITY",
    "government": "NON_EQUITY",
    "banks": "FINANCIALS",
    "computerservices": "TECHNOLOGY",
    "hotelsandmotels": "CONSUMER_CYCLICAL",
    **dict.fromkeys(
        (
            "diversifiedreits",
            "hotelandlodgingreits",
            "officereits",
            "otherspecialtyreits",
            "realestateholdinganddevelopment",
            "residentialreits",
            "retailreits",
        ),
        "REAL_ESTATE",
    ),
    **dict.fromkeys(
        (
            "coal&consumablefuels",
            "integratedoil&gas",
            "oil&gasequipment&services",
            "oil&gasexploration&production",
            "oil&gasrefining&marketing&transportation",
            "oil&gasstorage&transportation",
        ),
        "ENERGY",
    ),
}
ASSETS = {
    "Equity": "EQUITY",
    "Equities": "EQUITY",
    "Mutual Fund": "FUND",
    "ETP": "FUND",
    **dict.fromkeys(
        ("Cash", "Money Market", "FX", "Future", "Futures", "Cash Collateral and Margins", "Forwards", "Warrants"),
        "NON_EQUITY",
    ),
}
EXCHANGES = {
    "New York Stock Exchange Inc.": "XNYS",
    "New York Stock Exchange": "XNYS",
    "NASDAQ": "XNAS",
    "NASDAQ National Market System": "XNAS",
    "SIX Swiss Exchange": "XSWX",
    "Xetra": "XETR",
    "XETRA": "XETR",
    "Deutsche Boerse Xetra": "XETR",
    "London Stock Exchange": "XLON",
    "Tokyo Stock Exchange": "XJPX",
    "National Stock Exchange Of India": "XNSE",
    "Hong Kong Exchanges And Clearing Ltd": "XHKG",
    "Taiwan Stock Exchange": "XTAI",
    "Korea Exchange (Stock Market)": "XKRX",
    "Korea Exchange (Kosdaq)": "XKOS",
    "Shanghai Stock Exchange": "XSHG",
    "Shenzhen Stock Exchange": "XSHE",
    "Borsa Italiana": "XMIL",
    "Nyse Euronext - Euronext Paris": "XPAR",
    "Euronext Paris": "XPAR",
    "Toronto Stock Exchange": "XTSE",
    "Saudi Stock Exchange": "XSAU",
    "Bolsa De Madrid": "XMAD",
    "Euronext Amsterdam": "XAMS",
    "Bursa Malaysia": "XKLS",
    "Stock Exchange Of Thailand": "XBKK",
    "Johannesburg Stock Exchange": "XJSE",
    "Asx - All Markets": "XASX",
    "Australian Stock Exchange": "XASX",
    "Istanbul Stock Exchange": "XIST",
    "Nyse Euronext - Euronext Brussels": "XBRU",
    "Euronext Brussels": "XBRU",
    "Gretai Securities Market": "ROCO",
    "Nasdaq Omx Helsinki Ltd.": "XHEL",
    "Indonesia Stock Exchange": "XIDX",
    "Singapore Exchange": "XSES",
    "Bolsa Mexicana De Valores": "XMEX",
    "Wiener Boerse Ag": "XWBO",
    "Warsaw Stock Exchange/Equities/Main Market": "XWAR",
    "Athens Exchange S.A. Cash Market": "ASEX",
    "Santiago Stock Exchange": "XSGO",
    "Kuwait Stock Exchange": "XKUW",
    "Nyse Euronext - Euronext Lisbon": "XLIS",
    "Tel Aviv Stock Exchange": "XTAE",
    "Qatar Exchange": "DSMD",
    "Dubai Financial Market": "XDFM",
    "Irish Stock Exchange - All Market": "XDUB",
    "Omx Nordic Exchange Copenhagen A/S": "XCSE",
    "Oslo Bors Asa": "XOSL",
    "New Zealand Exchange Ltd": "XNZE",
    "Egyptian Exchange": "XCAI",
    "Bse Ltd": "XBOM",
    "Bolsa De Valores De Colombia": "XBOG",
    "Nyse Mkt Llc": "XASE",
    "Prague Stock Exchange": "XPRA",
    "Budapest Stock Exchange": "XBUD",
    "Cboe BZX": "BATS",
    "Copenhagen Stock Exchange": "XCSE",
    "Euronext Lisbon": "XLIS",
    "Helsinki Stock Exchange": "XHEL",
    "Irish Stock Exchange": "XDUB",
    "Mercado Continuo Espana": "XMAD",
    "Milan Stock Exchange": "XMIL",
    "New Zealand Exchange": "XNZE",
    "Oslo Stock Exchange": "XOSL",
    "Stockholm Stock Exchange": "XSTO",
    "Vienna Stock Exchange": "XWBO",
}


def mapped(dataset: str, key: str) -> str:
    """Unknown keys stay visible with a blank target for review before seeding provider_value_map."""
    if dataset == "assetClass":
        return ASSETS.get(key, "")
    if dataset == "exchange":
        return EXCHANGES.get(key, "")
    return SECTORS.get(re.sub(r"[-_ ]", "", key.lower()), "")
