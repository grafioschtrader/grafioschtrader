#!/usr/bin/env python3
"""Measure the sector sources against a read-only GT snapshot. Python 3.11+, standard library and MariaDB CLI.

    python scripts/probe_sector_coverage.py --dry-run
    python scripts/probe_sector_coverage.py --date 2026-12-12 --currency CHF --issuers --eulerpool

Supply GT_DB_PASSWORD and optionally GT_MYSQL_BIN as for the other maintenance scripts. For the keyed Eulerpool
pass supply GT_PROBE_KEY_EULERPOOL, as in FundamentalSourceCoverageProbeTest. --eulerpool-keyless is a separate
measurement. The two modes never share a cache. To replay the equity snapshot pass --findb-sha from summary.json.

The measured universe is active OR held on the cutoff. The latest provider compositions apply even to a historical
cutoff. Results and daily response caches stay outside the repository. Only provider_keys.csv contains no GT data.
"""

from __future__ import annotations

import argparse
import os
import tempfile
from concurrent.futures import ThreadPoolExecutor
from datetime import date
from pathlib import Path

from sector_probe.classification import classify
from sector_probe.identity import EquityIndex
from sector_probe.inventory import inventory_sql, query
from sector_probe.report import reports
from sector_probe.sources import Source, download, snapshot, yahoo_sample


def arguments():
    folder = Path(tempfile.gettempdir()) / "gt-sector-probe"
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--user", default="grafioschtrader")
    parser.add_argument("--password", default=os.getenv("GT_DB_PASSWORD", ""))
    parser.add_argument("--host", default="localhost")
    parser.add_argument("--database", default="grafioschtrader")
    parser.add_argument("--date", type=date.fromisoformat, default=date.today())
    parser.add_argument("--currency", default="CHF")
    parser.add_argument("--cache-dir", type=Path, default=folder / "cache")
    parser.add_argument("--out-dir", type=Path, default=folder / "report")
    parser.add_argument("--findb-sha", help="pin all equity files to this full Git commit id")
    parser.add_argument("--skip-yahoo", action="store_true")
    parser.add_argument("--limit", type=int, default=0, help="cap the Yahoo comparison sample")
    parser.add_argument("--delay", type=float, default=1.0, help="seconds between Yahoo requests (minimum 0.6)")
    parser.add_argument("--issuers", action="store_true", help="query iShares, Xtrackers and US SPDR")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--eulerpool", action="store_true", help="use GT_PROBE_KEY_EULERPOOL")
    group.add_argument("--eulerpool-keyless", action="store_true")
    parser.add_argument(
        "--dry-run", action="store_true", help="print SQL and settings without any I/O to DB or providers"
    )
    args = parser.parse_args()
    if args.limit < 0 or not 0.6 <= args.delay < float("inf"):
        parser.error("Expected --limit >= 0 and --delay >= 0.6")
    if not args.dry_run:
        if not args.password:
            parser.error("Set GT_DB_PASSWORD")
        if args.eulerpool and not os.getenv("GT_PROBE_KEY_EULERPOOL"):
            parser.error("Set GT_PROBE_KEY_EULERPOOL for the keyed measurement")
        root = Path(__file__).resolve().parents[1]
        if any(path.resolve().is_relative_to(root) for path in (args.cache_dir, args.out_dir)):
            parser.error("Choose cache and report directories outside the repository")
    return args


def providers(args):
    """Throttle each host independently. Daily caches must never mix keyless and licensed measurements."""
    cache = args.cache_dir / str(date.today())
    if args.issuers:
        for name in ("ISHARES", "XTRACKERS", "SPDR"):
            yield Source(cache, name, 1.2)
    if args.eulerpool or args.eulerpool_keyless:
        yield Source(cache if args.eulerpool else cache / "keyless", "EULERPOOL", 0.65)
    if not args.skip_yahoo:
        yield Source(cache, "YAHOO", args.delay)


def main():
    args = arguments()
    if args.dry_run:
        print(inventory_sql(args.date, args.currency))
        print(f"FinanceDatabase equities at {args.findb_sha or 'main (resolve SHA once)'}")
        print(f"Cache: {args.cache_dir}\nReports: {args.out_dir}")
        return
    rows = [s for s in query(args) if s.active or s.positions]
    public = sorted(
        (s for s in rows if not s.private and s.kind in ("EQUITY", "FUND")), key=lambda s: (not s.positions, s.id)
    )
    findb = Source(args.cache_dir, "FINDB", 0.6)
    revision, paths = snapshot(findb, args.findb_sha)
    keys = set()
    index = EquityIndex(paths, keys)
    sources = list(providers(args))
    sample = yahoo_sample(public, index)[: args.limit or None]

    def collect(source):
        token = os.environ["GT_PROBE_KEY_EULERPOOL"] if source.name == "EULERPOOL" and args.eulerpool else ""
        return download(source, sample if source.name == "YAHOO" else public, token)

    with ThreadPoolExecutor(max_workers=5) as executor:
        answers = [answer for group in executor.map(collect, sources) for answer in group]
    profiles, replication = classify(rows, answers, index, keys, args.date)
    free = profiles
    if args.eulerpool or args.eulerpool_keyless:
        # Removing Eulerpool also changes canonical sectors in other providers' funds.
        free, _ = classify(rows, [a for a in answers if a.source != "EULERPOOL"], index, keys, args.date)
    reports(args, rows, profiles, free, replication, index, keys, [findb, *sources], revision)
    print(f"Local reports: {args.out_dir}")
    for source in sources:
        print(f"{source.name}: {source.requests} requests, {source.cached} cache hits, {dict(source.errors)}")
        if source.stopped:
            raise SystemExit(f"Incomplete measurement: {source.name} stopped")


if __name__ == "__main__":
    main()
