"""Parse provider formats into signed fractions of their declared basis, without any rounding."""

from __future__ import annotations

import csv
import io
import json
import math
import re
import zipfile
from dataclasses import dataclass, field
from datetime import date, timedelta
from xml.etree import ElementTree

from .sources import Download, issuer_url

MAX_ROWS = 5000
MAX_UNZIPPED = 100 * 1024 * 1024
PARTS = ("stock", "bond", "cash", "other", "preferred", "convertible")


@dataclass
class Holding:
    weight: float
    isin: str
    exchange: str
    ticker: str
    asset: str
    sector: str


@dataclass
class Content:
    holdings: list[Holding] = field(default_factory=list)
    sectors: list[tuple[str, float]] = field(default_factory=list)
    split: dict[str, float] | None = None
    as_of: date | None = None
    missing_weights: int = 0
    returned_isin: str | None = None


def number(value) -> float:
    """Missing, invalid and non-finite numbers must not silently become zero."""
    if isinstance(value, dict):
        value = value["raw"]
    if isinstance(value, str):
        value = re.sub(r"[’',\s]", "", value)
    result = float(value)
    if not math.isfinite(result):
        raise ValueError("non-finite")
    return result


def effective_date(value: str) -> date | None:
    """Accept English issuer dates regardless of the measuring machine's locale, and Excel's 1900 system."""
    if re.fullmatch(r"\d{5}(\.\d+)?", value):
        return date(1899, 12, 30) + timedelta(days=int(float(value)))
    match = re.search(r"(\d{1,2})[-/ ]([A-Za-z]{3,4})[-/ ](\d{4})", value)
    if match:
        months = "jan feb mar apr may jun jul aug sep oct nov dec".split()
        return date(int(match[3]), 1 + months.index(match[2][:3].lower()), int(match[1]))
    return None


def ishares(answer: Download) -> Content:
    """BlackRock's CH holdings table has parallel arrays. Some portals still return the older CSV."""
    if not answer.body.lstrip().startswith(b"{"):
        return ishares_csv(answer.body)
    data = json.loads(answer.body)
    if f"portfolioId={data['productId']}&" not in issuer_url(answer.security)[1]:
        raise ValueError("product id mismatch")
    table = data["componentsByNameMap"]["holdings"]["containersByNameMap"]["all"]["dataPointsByNameMap"]
    fields = {k: v["value"] for k, v in table.items()}
    weights = fields["holdingPercent"]
    isins = fields.get("isin") or [""] * len(weights)
    rows = zip(
        weights, isins, fields["exchange"], fields["ticker"], fields["assetClass"], fields["sectorName"], strict=True
    )
    return Content(
        [Holding(number(w) / 100, i or "", e or "", t or "", a or "", s or "") for w, i, e, t, a, s in rows],
        as_of=date.fromisoformat(str(fields["asOfDate"])),
    )


def ishares_csv(body: bytes) -> Content:
    rows = csv.reader(io.StringIO(body.decode("utf-8-sig")))
    day = effective_date(" ".join(next(rows)))
    header = next(row for row in rows if "Weight (%)" in row)
    result = Content(as_of=day)
    for row in rows:
        if len(row) <= 1:
            continue
        cells = dict(zip(header, row, strict=True))
        result.holdings.append(
            Holding(
                number(cells["Weight (%)"]) / 100,
                cells.get("ISIN", ""),
                cells["Exchange"],
                cells["Ticker"],
                cells["Asset Class"],
                cells["Sector"],
            )
        )
    return result


def xml(archive: zipfile.ZipFile, name: str):
    """Never extract files. Limit decompression and refuse DTDs in issuer workbooks."""
    with archive.open(name) as file:
        data = file.read(MAX_UNZIPPED + 1)
    if len(data) > MAX_UNZIPPED or b"<!DOCTYPE" in data:
        raise ValueError("invalid workbook")
    return ElementTree.fromstring(data)


def sheet_rows(body: bytes):
    """Read sparse XLSX rows by column address, including shared and inline strings."""
    with zipfile.ZipFile(io.BytesIO(body)) as archive:
        if sum(info.file_size for info in archive.infolist()) > MAX_UNZIPPED:
            raise ValueError("oversize workbook")
        strings = []
        if "xl/sharedStrings.xml" in archive.namelist():
            strings = ["".join(si.itertext()) for si in xml(archive, "xl/sharedStrings.xml")]
        for name in archive.namelist():
            if not re.fullmatch(r"xl/worksheets/sheet\d+.xml", name):
                continue
            for row in xml(archive, name).findall(".//{*}row"):
                fields = {}
                for cell in row.findall("{*}c"):
                    column = re.sub(r"\d+$", "", cell.attrib["r"])
                    value = cell.findtext("{*}v", "")
                    if cell.get("t") == "s":
                        value = strings[int(value)]
                    elif cell.get("t") == "inlineStr":
                        value = "".join(cell.itertext())
                    fields[column] = value.strip()
                yield fields


def workbook(answer: Download, keys: set) -> Content:
    """DWS weights are fractions. SPDR weights are percent and its Identifier can be a CUSIP."""
    dws = answer.source == "XTRACKERS"
    weight = "Weighting" if dws else "Weight"
    required = {weight, "ISIN", "Exchange", "Type of Security"} if dws else {weight, "Identifier", "Ticker", "Sector"}
    result = Content()
    columns = {}
    for cells in sheet_rows(answer.body):
        if not columns:
            if required.issubset(cells.values()):
                columns = cells
            elif "Holdings:" in cells.values() or "As of" in " ".join(cells.values()):
                result.as_of = next((d for v in cells.values() if (d := effective_date(v))), None)
            continue
        row = {name: cells.get(column, "") for column, name in columns.items()}
        if not row[weight] and not (row.get("ISIN") or row.get("Ticker")):
            continue
        if row[weight] == "N/A":
            # A missing weight makes the composition insufficient, but still supplies mapping vocabulary.
            for column, dataset in (("Type of Security", "assetClass"), ("Exchange", "exchange"), ("Sector", "sector")):
                if row.get(column):
                    keys.add((answer.source, dataset, row[column]))
            result.missing_weights += 1
            continue
        if dws:
            # Industry Classification is a finer, different taxonomy. No issuer sector can be inferred from it.
            item = Holding(number(row[weight]), row["ISIN"], row["Exchange"], "", row["Type of Security"], "")
        else:
            item = Holding(number(row[weight]) / 100, row["Identifier"], "", row["Ticker"], "", row["Sector"])
        result.holdings.append(item)
    if not columns:
        raise ValueError("missing holdings header")
    return result


def eulerpool(answer: Download) -> Content:
    """Eulerpool's updated_at is the import time, so it is never used as the fund date."""
    data = json.loads(answer.body)
    if not data:
        return Content()
    if answer.dataset == "profile":
        sector = data.get("sector")
        return Content(sectors=[(sector, 1.0)] if sector else [], returned_isin=data["isin"])
    if answer.dataset == "holdings":
        return Content(
            [
                Holding(
                    number(row["percent"]) / 100,
                    row.get("isin") or "",
                    "",
                    row.get("symbol") or "",
                    row.get("assetType") or "",
                    "",
                )
                for row in data
            ]
        )
    return Content(sectors=[(row["industry"] or "", number(row["exposure"]) / 100) for row in data])


def yahoo(answer: Download, keys: set) -> Content:
    """Only topHoldings describes a fund. Never substitute its assetProfile or count its top ten as complete."""
    result = json.loads(answer.body)["quoteSummary"].get("result")
    if not result:
        return Content()
    asset = result[0].get("assetProfile") or {}
    if answer.security.kind == "EQUITY":
        if asset.get("sectorKey"):
            keys.add(("YAHOO", "sectorKey", asset["sectorKey"]))
        sector = asset.get("sector") or asset.get("sectorKey")
        return Content(sectors=[(sector, 1.0)] if sector else [])
    top = result[0].get("topHoldings") or {}
    split = {}
    for key in PARTS:
        value = top.get(key + "Position")
        if value is not None and value != {}:
            split[key] = number(value)
    weights = [(k, number(v)) for row in top.get("sectorWeightings") or [] for k, v in row.items()]
    return Content(sectors=weights, split=split)


def parse(answer: Download, keys: set) -> Content:
    """Collect vocabulary even for an answer later rejected by a balance or replication check."""
    if answer.source == "YAHOO":
        data = yahoo(answer, keys)
    elif answer.source == "EULERPOOL":
        data = eulerpool(answer)
    elif answer.source == "ISHARES":
        data = ishares(answer)
    else:
        data = workbook(answer, keys)
    if len(data.holdings) > MAX_ROWS:
        raise ValueError("row limit")
    for row in data.holdings:
        for dataset, key in (("sector", row.sector), ("assetClass", row.asset), ("exchange", row.exchange)):
            if key:
                keys.add((answer.source, dataset, key))
    dataset = sector_dataset(answer)
    keys.update((answer.source, dataset, key) for key, _ in data.sectors if key)
    return data


def sector_dataset(answer: Download) -> str:
    if answer.source == "YAHOO":
        return "assetProfile" if answer.security.kind == "EQUITY" else "sectorWeightings"
    return "sectors" if answer.dataset == "sectors" else "sector"
