"""Local measurement tables. Only the provider vocabulary may leave the measuring machine."""

from __future__ import annotations

import csv
import json
import math
from collections import Counter
from itertools import combinations

from .classification import ORDER, UNKNOWN, Profile
from .identity import mapped, valid_isin
from .inventory import FUNDS


def write(path, header, rows):
    with path.open("w", encoding="utf-8", newline="") as file:
        writer = csv.writer(file, lineterminator="\n")
        writer.writerow(header.split())
        writer.writerows(rows)


def population(rows):
    rows = list(rows)
    return {
        "securities": len(rows),
        "active": sum(bool(s.active) for s in rows),
        "held": sum(bool(s.positions) for s in rows),
        "open_positions": sum(s.positions for s in rows),
        "distinct_funds": len({valid_isin(s.isin) or s.id for s in rows if s.instrument in FUNDS}),
        "held_funds": len({valid_isin(s.isin) or s.id for s in rows if s.instrument in FUNDS and s.positions}),
        "fund_value": math.fsum(s.value for s in rows if s.instrument in FUNDS),
        "missing_valuations": sum(s.missing for s in rows),
        "value": math.fsum(s.value for s in rows),
    }


def select(rows, profiles, replication, allow_blocked=False):
    """Keep the first acceptable answer, including a PARTIAL one. No rating-based reordering."""
    selected = {}
    for sec in rows:
        if sec.kind == "FUND" and not allow_blocked and (sec.leverage != 1 or replication[sec.id] == "SYNTHETIC"):
            continue
        for name in ORDER:
            profile = profiles[sec.id].get(name)
            if profile and profile.accepted:
                selected[sec.id] = profile
                break
    for sec in rows:
        if sec.kind == "PROXY" and not sec.private and sec.target in selected:
            target = selected[sec.target]
            if target.security.leverage == 1 and (
                target.security.kind == "EQUITY" or replication[sec.target] == "PHYSICAL"
            ):
                selected[sec.id] = Profile(sec, "PROXY", target.status, target.weights, identified=target.identified)
    return selected


def gain(rows, selected, baseline):
    extra = population(
        s
        for s in rows
        if s.id in selected and selected[s.id].resolved and (s.id not in baseline or not baseline[s.id].resolved)
    )
    denominator = math.fsum(s.value for s in rows)
    extra["value_percentage_points"] = 100 * extra["value"] / denominator if denominator > 0 else None

    def covered(distributions):
        return math.fsum(p.security.value * (1 - p.weights.get(UNKNOWN, 0)) for p in distributions.values())

    change = covered(selected) - covered(baseline)
    extra["net_attributed_value_change"] = change
    extra["net_attributed_percentage_points"] = 100 * change / denominator if denominator > 0 else None
    return extra


def diagnostics(profiles):
    by_source = {}
    for name in (*ORDER, "YAHOO.legacy"):
        attempts = [group[name] for group in profiles.values() if name in group]
        stats = Counter()
        for p in attempts:
            stats.update(p.stats)
        ratios = {}
        for num, den in (
            ("exact", "equities"),
            ("normalised", "equities"),
            ("canonical_isin", "equities"),
            ("identified", "rows"),
            ("disagree", "compared"),
        ):
            if stats[den] and (num not in ("exact", "normalised") or name == "ISHARES"):
                ratios[num + "_share"] = stats[num] / stats[den]
        by_source[name] = {
            "outcomes": dict(Counter(p.status for p in attempts)),
            "fund_outcomes": dict(Counter(p.status for p in attempts if p.security.kind == "FUND")),
            "constituents": dict(stats),
            "ratios": ratios,
            "resolved": population(p.security for p in attempts if p.resolved),
        }
    return by_source


def yahoo_comparison(profiles):
    stats = Counter()
    for group in profiles.values():
        if "YAHOO" not in group:
            continue
        current, old = group["YAHOO"], group["YAHOO.legacy"]
        stats["sample"] += 1
        stats[old.method] += 1
        stats["different_symbol"] += current.symbol != old.symbol
        stats["current_resolved"] += current.resolved
        stats["legacy_resolved"] += old.resolved
        if current.resolved and group.get("FINDB") and group["FINDB"].resolved:
            stats["compared"] += 1
            stats["disagree"] += max(current.weights, key=current.weights.get) != next(iter(group["FINDB"].weights))
    return dict(stats)


def summary(rows, profiles, replication, selected, free):
    resolved = {i: p for i, p in selected.items() if p.resolved}
    unrestricted = select(rows, profiles, replication, allow_blocked=True)
    lost = [s for s in rows if s.id not in selected and s.id in unrestricted and unrestricted[s.id].resolved]
    return {
        "active": population(s for s in rows if s.active),
        "held": population(s for s in rows if s.positions),
        "active_or_held": population(rows),
        "resolved": population(s for s in rows if s.id in resolved),
        "incremental": {
            name: population(p.security for p in resolved.values() if p.source == name) for name in (*ORDER, "PROXY")
        },
        "eulerpool_over_free": gain(rows, selected, free),
        "lost_without_proxy": population(lost),
        "lost_synthetic": population(s for s in lost if replication[s.id] == "SYNTHETIC"),
        "lost_leveraged": population(s for s in lost if s.leverage != 1),
        "replication_unconfirmed": population(
            s for s in rows if s.kind == "FUND" and s.id in resolved and replication[s.id] == "UNKNOWN"
        ),
        "sources": diagnostics(profiles),
        "yahoo": yahoo_comparison(profiles),
    }


def comparisons(rows, profiles, replication):
    """Total variation includes non-equity and unclassified residuals on both sides."""
    for sec in rows:
        if sec.kind != "FUND":
            continue
        available = [
            profiles[sec.id][k]
            for k in ORDER
            if k != "CATEGORY_ESTIMATE" and k in profiles[sec.id] and profiles[sec.id][k].accepted
        ]
        for a, b in combinations(available, 2):
            distance = math.fsum(
                abs(a.weights.get(k, 0) - b.weights.get(k, 0)) for k in a.weights.keys() | b.weights.keys()
            )
            yield sec.id, sec.isin[:2], replication[sec.id], a.source, b.source, distance / 2


def measurements(rows, profiles, replication, selected):
    for sec in rows:
        for p in profiles[sec.id].values():
            yield (
                sec.id,
                sec.kind,
                sec.mic,
                sec.isin[:2],
                sec.active,
                sec.positions,
                sec.value,
                p.source,
                p.method,
                p.symbol,
                p.status,
                p is selected.get(sec.id),
                p.raw_sum,
                p.raw_unknown,
                p.identified,
                p.weights.get(UNKNOWN, 0) if p.weights else None,
                replication[sec.id],
                sec.leverage,
                p.age,
                json.dumps(p.split, sort_keys=True),
                json.dumps(p.stats, sort_keys=True),
                json.dumps(p.weights),
            )


def sample(rows):
    """Cover each instrument and main exchange, then fill from different exchange and asset class combinations."""
    buckets = {}
    for s in sorted(rows, key=lambda s: (not s.positions, s.id)):
        if not s.private:
            buckets.setdefault((s.instrument, s.mic, s.assetclass), []).append(s)
    picked = {}
    for field, values in (
        ("instrument", sorted({key[0] for key in buckets})),
        ("mic", ("XSWX", "XETR", "XNYS", "XNAS")),
    ):
        for value in values:
            item = next((s for group in buckets.values() for s in group if getattr(s, field) == value), None)
            if item:
                picked[item.id] = item
    for group in buckets.values():
        if len(picked) >= 30:
            break
        picked.setdefault(group[0].id, group[0])
    return picked.values()


def reports(args, rows, profiles, free, replication, index, keys, sources, revision):
    out = args.out_dir
    out.mkdir(parents=True, exist_ok=True)
    selected = select(rows, profiles, replication)
    report = summary(rows, profiles, replication, selected, select(rows, free, replication))
    report.update(
        date=str(args.date),
        currency=args.currency,
        findb_commit=revision,
        findb_rows=dict(index.stats),
        eulerpool="keyed" if args.eulerpool else "keyless" if args.eulerpool_keyless else "disabled",
        ambiguities=dict(Counter(row[0] for row in index.ambiguities)),
    )
    report["downloads"] = {
        s.name: {
            "requests": s.requests,
            "cached": s.cached,
            "pause_seconds": s.delay,
            "errors": dict(s.errors),
            "stopped": s.stopped,
        }
        for s in sources
    }
    (out / "summary.json").write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    write(
        out / "provider_keys.csv",
        "source dataset provider_key target taxonomy",
        ((s, d, k, mapped(d, k), taxonomy(s, d)) for s, d, k in sorted(keys)),
    )
    write(out / "ambiguous.csv", "kind key candidates", sorted(index.ambiguities))
    write(
        out / "measurements.csv",
        "id kind mic domicile active positions value source method symbol status selected raw_sum raw_unclassified "
        "identified_weight unclassified replication leverage age_days asset_split counts weights",
        measurements(rows, profiles, replication, selected),
    )
    write(
        out / "distances.csv",
        "id domicile replication source_a source_b distance",
        comparisons(rows, profiles, replication),
    )
    security_reports(out, rows, selected)


def security_reports(out, rows, selected):
    """Keep the same columns for resolved, unresolved and manually reviewed securities."""
    header = "id name isin ticker mic instrument assetclass kind active private positions missing value source weights"

    def detail(sec):
        p = selected.get(sec.id)
        return (
            sec.id,
            sec.name,
            sec.isin,
            sec.ticker,
            sec.mic,
            sec.instrument,
            sec.assetclass,
            sec.kind,
            sec.active,
            sec.private,
            sec.positions,
            sec.missing,
            sec.value,
            p.source if p else "",
            json.dumps(p.weights) if p else "",
        )

    for resolved, name in ((True, "resolved"), (False, "unresolved")):
        write(
            out / f"{name}.csv",
            header,
            (detail(s) for s in rows if bool(s.id in selected and selected[s.id].resolved) == resolved),
        )
    write(out / "sample.csv", header, map(detail, sample(rows)))


def taxonomy(source, dataset):
    """Eulerpool sector distributions mix several families. Leave their taxonomy explicit as unknown."""
    if dataset in ("assetClass", "exchange"):
        return ""
    if source == "YAHOO":
        return "MORNINGSTAR_STYLE"
    return "UNKNOWN" if dataset == "sectors" else "GICS_STYLE"
