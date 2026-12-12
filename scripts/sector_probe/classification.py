"""Separate delivered data, identified issues and sector coverage eligible for publication."""

from __future__ import annotations

import math
import zipfile
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from datetime import date
from xml.etree.ElementTree import ParseError

from .formats import Content, Holding, parse, sector_dataset
from .identity import EquityIndex, conflict, mapped, normalize, valid_isin
from .inventory import Security
from .sources import Download

UNKNOWN = "UNCLASSIFIED"
NON_EQUITY = "NON_EQUITY"
# Independent of the order in which the downloads completed.
ORDER = (
    "DERIVED",
    "FINDB",
    "EULERPOOL.profile",
    "ISHARES",
    "XTRACKERS",
    "SPDR",
    "EULERPOOL.holdings",
    "EULERPOOL.sectors",
    "YAHOO",
    "CATEGORY_ESTIMATE",
)


@dataclass
class Profile:
    security: Security
    source: str
    status: str
    weights: dict[str, float] = field(default_factory=dict)
    raw_sum: float | None = None
    raw_unknown: float | None = None
    age: int | None = None
    identified: float = 0
    split: dict[str, float] = field(default_factory=dict)
    stats: Counter = field(default_factory=Counter)
    symbol: str = ""
    method: str = ""

    @property
    def accepted(self) -> bool:
        return self.status in ("VALID", "PARTIAL")

    @property
    def resolved(self) -> bool:
        """A delivered list containing only unknowns contributes no coverage."""
        return self.accepted and any(w != 0 for k, w in self.weights.items() if k != UNKNOWN)


def single(sec: Security, source: str, sector: str, method: str = "") -> Profile:
    if not sector:
        return Profile(sec, source, "NOT_FOUND", method=method)
    return Profile(sec, source, "VALID", {sector: 1.0}, 1.0, 0.0, identified=float(sec.kind == "EQUITY"), method=method)


def finish(profile: Profile, weights: dict, unknown_gross: float | None = None, gross: float | None = None) -> None:
    """Close a signed distribution on its largest component. Only explicit unknown holdings can be negative."""
    if unknown_gross is None:
        unknown_gross = weights[UNKNOWN] = 1.0 - math.fsum(weights.values())
        if unknown_gross < -1e-9:
            profile.status = "INVALID"
            return
        gross = math.fsum(abs(w) for w in weights.values())
    largest = max(weights, key=lambda key: abs(weights[key]))
    weights[largest] = 1.0 - math.fsum(w for key, w in weights.items() if key != largest)
    profile.weights = dict(weights)
    profile.status = "VALID" if gross and unknown_gross / gross <= 0.15 else "PARTIAL"


def aggregate(profile: Profile, content: Content, dataset: str) -> None:
    """Yahoo supplies the equity sleeve. Eulerpool sectors describe the whole fund."""
    sectors = defaultdict(float)
    for key, weight in content.sectors:
        target = mapped(dataset, key)
        if target:
            sectors[target] += weight
    total = profile.raw_sum = math.fsum(w for _, w in content.sectors)
    stock, other = 1.0, 0.0
    if content.split is not None:
        split = profile.split = content.split
        if "stock" not in split:
            profile.status = "INSUFFICIENT"
            return
        stock = split["stock"]
        other = math.fsum(v for k, v in split.items() if k != "stock")
    profile.raw_unknown = 1 - other - stock * math.fsum(sectors.values())
    if content.split is not None and len(content.split) == 6:
        if not 0.99 <= stock + other <= 1.01:
            profile.status = "INVALID"
            return
        stock, other = stock / (stock + other), other / (stock + other)
    if stock and not content.sectors:
        profile.status = "INSUFFICIENT"
        return
    if stock and not 0.99 <= total <= 1.01:
        profile.status = "INVALID"
        return
    weights = {k: v * stock / total for k, v in sectors.items()} if stock else {}
    weights[NON_EQUITY] = weights.get(NON_EQUITY, 0.0) + other
    finish(profile, weights)


def holding_sector(row: Holding, profile: Profile, index: EquityIndex, known: dict, observations: dict | None) -> str:
    """Resolve a constituent independently of other holdings of the fund. Missing type needs positive equity proof."""
    asset = mapped("assetClass", row.asset)
    isin = valid_isin(row.isin)
    if asset == NON_EQUITY:
        return NON_EQUITY
    if asset != "EQUITY" and not (not row.asset and isin in index.isins):
        return UNKNOWN
    stats = profile.stats
    stats["equities"] += 1
    mic = mapped("exchange", row.exchange)
    if profile.source == "ISHARES":
        for key, lookup, symbol in (
            ("exact", index.exact, row.ticker),
            ("normalised", index.listings, normalize(row.ticker)),
        ):
            hits = lookup.get((mic, symbol), set())
            if hits and not conflict(hits) and not any(isin and h.isin and h.isin != isin for h in hits):
                stats[key] += 1
    issue, method = index.resolve(isin, mic, row.ticker)
    if not issue:
        stats["ambiguous"] += method != "NO_IDENTITY"
        return UNKNOWN
    profile.identified += row.weight
    stats["identified"] += 1
    own = mapped("sector", row.sector)
    canonical = mapped("sector", issue.sector)
    if canonical and any(item.sector for item in index.isins.get(issue.isin, ())):
        stats["canonical_isin"] += 1
        if own:
            stats["compared"] += 1
            stats["disagree"] += own != canonical
    key = issue.isin or (mic, normalize(row.ticker))
    if own and observations is not None:
        observations[key][profile.source].add(own)
    return canonical or known.get(key) or own or UNKNOWN


def holdings(profile: Profile, content: Content, index: EquityIndex, known: dict, observations: dict | None) -> None:
    """Gross unknown exposure is measured before netting. Only complete lists inside the band are scaled."""
    totals = defaultdict(float)
    gross = unknown = 0.0
    for row in content.holdings:
        sector = holding_sector(row, profile, index, known, observations)
        totals[sector] += row.weight
        gross += abs(row.weight)
        if sector == UNKNOWN:
            unknown += abs(row.weight)
    profile.raw_sum = math.fsum(totals.values())
    profile.raw_unknown = totals.get(UNKNOWN, 0)
    profile.stats["rows"] = len(content.holdings)
    if content.missing_weights:
        profile.stats["missing_weights"] = content.missing_weights
        profile.status = "INSUFFICIENT"
        return
    if not 0.99 <= profile.raw_sum <= 1.01:
        profile.status = "INVALID"
        return
    finish(profile, {k: w / profile.raw_sum for k, w in totals.items()}, unknown, gross)


def evaluate(
    answer: Download, day: date, index: EquityIndex, keys: set, known: dict, observations: dict | None = None
) -> Profile:
    sec = answer.security
    source = answer.source
    if source == "EULERPOOL" or answer.dataset == "legacy":
        source += "." + answer.dataset
    profile = Profile(sec, source, answer.status, symbol=answer.symbol, method=answer.method)
    if not answer.body:
        return profile
    try:
        data = parse(answer, keys)
        if source == "EULERPOOL.profile" and data.sectors and data.returned_isin != sec.isin:
            index.ambiguities.add(("EULERPOOL_ISIN", sec.isin, str(data.returned_isin)))
            profile.status = "ISIN_CONFLICT"
            return profile
        if data.as_of:
            profile.age = (day - data.as_of).days
        if data.holdings:
            holdings(profile, data, index, known, observations)
            if not profile.resolved and profile.accepted and not profile.stats["identified"]:
                profile.status = "INSUFFICIENT"
        elif data.sectors or data.split:
            aggregate(profile, data, sector_dataset(answer))
            if sec.kind == "EQUITY" and profile.resolved:
                profile.identified = 1.0
        else:
            profile.status = "NOT_FOUND"
        if profile.age is not None and profile.age > 120:
            profile.status = "STALE"
    except (
        KeyError,
        TypeError,
        ValueError,
        IndexError,
        AttributeError,
        StopIteration,
        ParseError,
        zipfile.BadZipFile,
        OverflowError,
    ):
        profile.status = "STRUCTURE_CHANGED"
    return profile


def initial_profiles(securities: list[Security], index: EquityIndex):
    """Category profiles and local equity matches are available without a provider request."""
    profiles = defaultdict(dict)
    for sec in securities:
        if sec.kind == "NON_EQUITY":
            profiles[sec.id]["DERIVED"] = single(sec, "DERIVED", NON_EQUITY)
        elif sec.kind == "EQUITY":
            item, method = index.resolve(valid_isin(sec.isin), sec.mic, sec.ticker)
            sector = mapped("sector", item.sector) if item else ""
            profiles[sec.id]["FINDB"] = single(sec, "FINDB", sector, method)
        elif sec.assetclass == "REAL_ESTATE" and sec.kind == "FUND":
            profiles[sec.id]["CATEGORY_ESTIMATE"] = single(sec, "CATEGORY_ESTIMATE", "REAL_ESTATE")
    return profiles


def classify(securities: list[Security], answers: list[Download], index: EquityIndex, keys: set, day: date):
    """Build the common sector dictionary first. Only accepted public issuer files contribute observations."""
    profiles = initial_profiles(securities, index)
    replication = {s.id: s.replication for s in securities}
    known = {}
    observations = defaultdict(lambda: defaultdict(set))
    funds = []
    for answer in answers:
        sec = answer.security
        if answer.replication != "UNKNOWN":
            replication[sec.id] = answer.replication
        if sec.kind == "FUND":
            funds.append(answer)
            if (
                answer.source in ("ISHARES", "XTRACKERS", "SPDR")
                and sec.leverage == 1
                and replication[sec.id] != "SYNTHETIC"
            ):
                local = defaultdict(lambda: defaultdict(set))
                trial = evaluate(answer, day, index, keys, known, local)
                if trial.accepted:
                    for key, by_source in local.items():
                        observations[key][answer.source].update(by_source[answer.source])
            continue
        profile = evaluate(answer, day, index, keys, known)
        profiles[sec.id][profile.source] = profile
        if profile.source == "EULERPOOL.profile" and profile.resolved:
            known[sec.isin] = max(profile.weights, key=profile.weights.get)
    complete_sectors(securities, profiles, known, observations)
    for answer in funds:
        profile = evaluate(answer, day, index, keys, known)
        profiles[answer.security.id][profile.source] = profile
    return profiles, replication


def complete_sectors(securities, profiles, known, observations):
    """Use a unique issuer sector before Yahoo, keeping the earlier Eulerpool profile where one exists."""
    issuer = {}
    for key, by_source in observations.items():
        for name in ("ISHARES", "XTRACKERS", "SPDR"):
            sectors = by_source.get(name, set())
            if len(sectors) == 1:
                issuer[key] = name, next(iter(sectors))
                known.setdefault(key, issuer[key][1])
                break
    for sec in securities:
        if sec.kind != "EQUITY":
            continue
        key = valid_isin(sec.isin) or (sec.mic, normalize(sec.ticker))
        if key in issuer:
            name, sector = issuer[key]
            profiles[sec.id][name] = single(sec, name, sector, "CONSTITUENT")
        yahoo = profiles[sec.id].get("YAHOO")
        if yahoo and yahoo.resolved:
            known.setdefault(key, max(yahoo.weights, key=yahoo.weights.get))
