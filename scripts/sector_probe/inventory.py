"""Read the GT security universe and value outstanding positions in one currency at one cutoff."""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
from dataclasses import dataclass
from datetime import date
from pathlib import Path

INSTRUMENT = {
    0: "DIRECT_INVESTMENT",
    1: "ETF",
    2: "MUTUAL_FUND",
    3: "PENSION_FUNDS",
    4: "CFD",
    5: "FOREX",
    6: "ISSUER_RISK_PRODUCT",
    10: "NON_INVESTABLE_INDICES",
}
ASSETCLASS = (
    "EQUITIES",
    "FIXED_INCOME",
    "MONEY_MARKET",
    "COMMODITIES",
    "REAL_ESTATE",
    "MULTI_ASSET",
    "CONVERTIBLE_BOND",
    "CREDIT_DERIVATIVE",
    "CURRENCY_PAIR",
)
FUNDS = {"ETF", "MUTUAL_FUND", "PENSION_FUNDS"}


@dataclass(frozen=True)
class Security:
    """One listing across all accounts. A missing price or FX rate is counted separately from a zero value."""

    id: int
    name: str
    isin: str
    ticker: str
    mic: str
    currency: str
    instrument: str
    assetclass: str
    private: bool
    active: bool
    positions: int
    value: float
    missing: int
    leverage: float
    product: str
    derived: bool
    target: int | None
    intra: str
    udf: str
    history: str

    @property
    def kind(self) -> str:
        """Apply GT's instrument exclusions before category, then decide which public identifiers are needed."""
        if self.instrument in ("CFD", "FOREX", "NON_INVESTABLE_INDICES") or self.assetclass == "CURRENCY_PAIR":
            return "OUTSIDE"
        if self.derived:
            return "PROXY"
        if self.assetclass not in ("EQUITIES", "MULTI_ASSET", "REAL_ESTATE"):
            return "NON_EQUITY"
        if self.private:
            return "PRIVATE"
        if self.instrument == "DIRECT_INVESTMENT" and self.assetclass == "EQUITIES":
            return "EQUITY"
        return "FUND"

    @property
    def replication(self) -> str:
        return "SYNTHETIC" if re.search("swap|synthetic", self.name, re.I) else "UNKNOWN"


# Same position intervals, split correction and margin basis as HoldSecurityaccountSecurity.getPeriodHoldingsByTenant.
# A common reporting currency is necessary across tenants. Prefer the last quote on or before the cutoff, with
# historyquote_period for unquoted instruments. Aggregate per listing only after counting open accounts.
SQL = """
SELECT JSON_OBJECT(
  'id', s.id_securitycurrency, 'name', s.name, 'isin', UPPER(TRIM(IFNULL(s.isin,''))),
  'ticker', UPPER(TRIM(IFNULL(s.ticker_symbol,''))), 'mic', IFNULL(e.mic,''), 'currency', s.currency,
  'instrument', a.spec_invest_instrument, 'assetclass', a.category_type, 'private', s.id_tenant_private IS NOT NULL,
  'active', (s.active_from_date IS NULL OR s.active_from_date <= '{day}') AND s.active_to_date >= '{day}',
  'positions', IFNULL(h.accounts,0), 'missing', IF(h.accounts IS NOT NULL AND (q.price IS NULL OR q.fx IS NULL),
      h.accounts,0), 'value', IFNULL((h.units * q.price - h.margin_cost) * q.fx,0),
  'leverage', s.leverage_factor, 'product', IFNULL(s.product_link,''),
  'derived', s.id_link_securitycurrency IS NOT NULL,
  'target', IF(IFNULL(TRIM(s.formula_prices),'') IN ('','o') AND NOT EXISTS
      (SELECT 1 FROM security_derived_link l WHERE l.id_securitycurrency=s.id_securitycurrency),
      s.id_link_securitycurrency,NULL),
  'history', IF(sc.id_connector_history='gt.datafeed.yahoo',TRIM(IFNULL(sc.url_history_extend,'')),''),
  'intra', IF(sc.id_connector_intra='gt.datafeed.yahoo',TRIM(IFNULL(sc.url_intra_extend,'')),''),
  'udf', TRIM(IFNULL(JSON_VALUE(u.json_values, CONCAT('$.f',m.id_udf_metadata)),'')))
FROM security s
JOIN securitycurrency sc ON sc.id_securitycurrency=s.id_securitycurrency
JOIN stockexchange e ON e.id_stockexchange=s.id_stockexchange
JOIN assetclass a ON a.id_asset_class=s.id_asset_class
LEFT JOIN udf_metadata m ON m.id_user=0 AND m.udf_special_type=4
LEFT JOIN udf_data u ON u.id_user=0 AND u.entity='Security' AND u.id_entity=s.id_securitycurrency
LEFT JOIN (
  SELECT id_securitycurrency, COUNT(*) accounts, SUM(holdings * split_price_factor) units,
         SUM(holdings * IFNULL(margin_average_price,0)) margin_cost
  FROM hold_securityaccount_security
  WHERE from_hold_date <= '{day}' AND (to_hold_date IS NULL OR to_hold_date >= '{day}') AND holdings <> 0
  GROUP BY id_securitycurrency
) h ON h.id_securitycurrency=s.id_securitycurrency
LEFT JOIN (
  SELECT t.id_securitycurrency,
    COALESCE((SELECT p.price FROM historyquote_period p WHERE p.id_securitycurrency=t.id_securitycurrency
              AND '{day}' BETWEEN p.from_date AND p.to_date ORDER BY p.from_date DESC LIMIT 1),
             (SELECT hq.close FROM historyquote hq WHERE hq.id_securitycurrency=t.id_securitycurrency
              AND hq.date <= '{day}' ORDER BY hq.date DESC LIMIT 1)) price,
    IF(t.currency='{currency}',1,
       (SELECT fx.close FROM historyquote fx WHERE fx.id_securitycurrency=cp.id_securitycurrency
        AND fx.date <= '{day}' AND fx.close>0 ORDER BY fx.date DESC LIMIT 1)) fx
  FROM security t
  LEFT JOIN currencypair cp ON cp.from_currency=t.currency AND cp.to_currency='{currency}'
) q ON q.id_securitycurrency=h.id_securitycurrency
ORDER BY s.id_securitycurrency
"""


def inventory_sql(day: date, currency: str) -> str:
    """Interpolate only validated literals. The CLI receives a single SELECT."""
    if not re.fullmatch("[A-Z]{3}", currency):
        raise SystemExit("Expected a three-letter reporting currency")
    return SQL.format(day=day.isoformat(), currency=currency).strip()


def query(args) -> list[Security]:
    """Use the local CLI like check-hold-tables.mjs. JSON prevents tabs and newlines from shifting columns."""
    binary = os.getenv("GT_MYSQL_BIN") or shutil.which("mariadb") or shutil.which("mysql")
    if not binary and Path(r"C:\xampp\mysql\bin\mysql.exe").is_file():
        binary = r"C:\xampp\mysql\bin\mysql.exe"
    if not binary:
        raise SystemExit("Set GT_MYSQL_BIN to the mariadb or mysql client")
    cmd = [
        binary,
        "--no-defaults",
        f"--host={args.host}",
        f"--user={args.user}",
        f"--database={args.database}",
        "--batch",
        "--raw",
        "--skip-column-names",
        "--default-character-set=utf8mb4",
        "-e",
        inventory_sql(args.date, args.currency),
    ]
    env = dict(os.environ, MYSQL_PWD=args.password)
    result = subprocess.run(cmd, capture_output=True, env=env, encoding="utf-8")
    if result.returncode:
        raise SystemExit(f"MariaDB SELECT failed: {result.stderr.strip()}")
    rows = []
    for line in result.stdout.split("\n"):
        if line:
            fields = json.loads(line)
            fields["instrument"] = INSTRUMENT[fields["instrument"]]
            fields["assetclass"] = ASSETCLASS[fields["assetclass"]]
            rows.append(Security(**fields))
    if len({s.id for s in rows}) != len(rows):
        raise SystemExit("Duplicate security in inventory, check the system Yahoo UDF")
    return rows
