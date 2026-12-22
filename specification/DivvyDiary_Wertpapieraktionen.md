# Wertpapieraktionen zu den DivvyDiary-Meldungen vom 18.12.2026

**Code baseline:** backend 0.41.0, highest Flyway script `V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql`.

Die drei Fehlermeldungen in `error.txt` und die separat gemeldete Weiterleitung für BITO betreffen
**vier Wertpapiere und fünf Reverse-Splits mit ISIN-Wechsel**. Bei trivago änderte sich das Bezugsverhältnis
der US-Hinterlegungsscheine. Bei BITI fasst die Weiterleitung zwei zeitlich getrennte Zusammenlegungen
zusammen. Für keines der vier Wertpapiere ist eine Fusion zu erfassen.

## Zuordnung der Fehlermeldungen

| Zeile in `error.txt` | GT-ID (`idSecuritycurrency`) | Ticker | Name in der Meldung | ISIN in GT | Ziel bei DivvyDiary |
| ---: | ---: | --- | --- | --- | --- |
| 2 | 4148 | TRVG | Trivago NV | `US89686D1054` | `US89686D3035` |
| 51 | 4174 | BITI | ProShares Short Bitcoin Strategy ETF | `US74347G2912` | `US74350X2071` |
| 100 | 4218 | SETH | ProShares Short Ether ETF | `US74349Y2090` | `US74350P5926` |
| separat gemeldet | unbekannt | BITO | ProShares Bitcoin Strategy ETF | `US74347G4405` | `US74350X4051` |

`DivvyDiaryConnector.fetch` meldet bei einer permanenten Weiterleitung auf eine andere ISIN einen Fehler.
Die jeweilige `IOException` wiederholt dieselbe Meldung. Für den Abgleich zählt der erste Handelstag mit
der neuen Stückelung. Das Datum des Dividendenabrufs sagt nichts über den Zeitpunkt der Aktion aus.

## ISIN-Wechsel und Umtauschverhältnisse

Die Tabelle liest sich von **alten zu neuen Stücken**. Bei `5 → 1` erhält man für fünf alte Anteile
einen neuen Anteil. Die ProShares-Mitteilungen nennen jeweils die alte und neue CUSIP. Diese stehen
an den Stellen 3 bis 11 der US-ISIN.

| Ticker | Wirksam ab | Alte ISIN | Neue ISIN | Alt → neu | Beleg |
| --- | --- | --- | --- | ---: | --- |
| TRVG | 17.11.2023 | `US89686D1054` | `US89686D3035` | 5 → 1 | [Deutsche Bank, Depotbank][trvg] |
| BITI | 07.11.2024 | `US74347G2912` | `US74347G1849` | 5 → 1 | [ProShares vom 28.10.2024][biti24] |
| BITI | 19.11.2026 | `US74347G1849` | `US74350X2071` | 2 → 1 | [ProShares vom 03.11.2026][biti26] |
| SETH | 20.11.2025 | `US74349Y2090` | `US74350P5926` | 4 → 1 | [ProShares vom 04.11.2025][seth] |
| BITO | 19.11.2026 | `US74347G4405` | `US74350X4051` | 2 → 1 | [ProShares vom 03.11.2026][biti26] |

### TRVG – trivago N.V.

Ein American Depositary Share (ADS) entsprach bis zum Wechsel einer Aktie der Klasse A, danach fünf.
Aus 100 alten ADS wurden damit 20 neue ADS, die weiterhin dieselben 100 Aktien repräsentieren.
Die Zusammenlegung betrifft ausschliesslich die ADS. Die Depotbank verkaufte Bruchteile gesammelt und
verteilte den Nettoerlös an die Berechtigten. Der [Geschäftsbericht von trivago][trvg-report] bestätigt den
17.11.2023 und weist die am 13.11.2023 an ADS-Inhaber gezahlte Sonderdividende separat aus.

### BITI – ProShares Short Bitcoin ETF

Die [Zwischen-ISIN `US74347G1849`][biti-isin] galt vom 07.11.2024 bis einschliesslich 18.11.2026.
Wer vor dem ersten Termin 100 Anteile hielt und durchgehend investiert blieb, hatte nach dem ersten
Umtausch 20 und nach dem zweiten 10 Anteile. Wer dagegen 2025 100 Anteile kaufte und bis zum zweiten
Umtausch hielt, erhielt 50 Anteile. Ein einziger Eintrag über 10 → 1 würde diesen Kauf falsch behandeln.

### SETH – ProShares Short Ether ETF

Am 20.11.2025 wurden aus 100 alten Anteilen 25 neue. Für diesen ISIN-Wechsel genügt ein Umtausch.

### BITO – ProShares Bitcoin ETF

Am 19.11.2026 wurden aus 100 alten Anteilen 50 neue. BITO und BITI stehen in derselben Mitteilung.
Die [Produktseite von BITO][bito] bestätigt die neue CUSIP `74350X405`. Der erste BITI-Split vom
07.11.2024 betrifft BITO nicht.

### Gemeinsame Hinweise zu den ProShares-ETFs

Bei allen vier ETF-Zusammenlegungen löst ProShares Bruchteile in bar ein und leitet den Erlös an den Broker
weiter. Bereits am 27.09.2024 strich ProShares bei allen drei ETFs den Zusatz «Strategy» aus dem Namen.
Die Meldungen zu BITO und BITI enthalten noch die früheren Namen, jene zu SETH bereits den neuen.
Die [Namensänderungen][names] haben keinen eigenen Stückzahlfaktor.

## Abgleich in Grafioschtrader

1. Je Tabellenzeile prüfen, ob der ISIN-Wechsel oder der zugehörige Split bereits erfasst ist. Für fehlende
   Wechsel `SecurityActionType.ISIN_CHANGE` mit dem Wirksamkeitsdatum als `actionDate` vorsehen. Bei BITI
   die beiden Termine in zeitlicher Reihenfolge über die Zwischen-ISIN abbilden.
2. In `SecurityAction` die alte Stückzahl des Verhältnisses als `fromFactor` und die neue als `toFactor`
   verwenden. Der rechnerische Anspruch ist `Altbestand × toFactor / fromFactor`. Jede Zusammenlegung
   darf den Bestand nur einmal verändern, auch wenn der Kursanbieter denselben Split liefert.
3. Ganze Stücke und allfällige Barausgleiche je Termin mit der Depotabrechnung vergleichen. Die konkreten
   Ausgleichspreise gehen aus dem Fehlerprotokoll nicht hervor. Anschliessend den Dividendenabruf für die
   vier Ziel-ISINs prüfen und die Ausschüttungen rund um die Wechsel auf doppelte Einträge kontrollieren.

[trvg]: https://tss.gtb.db.com/FileView/Data.aspx?URL=dbdr%2Fpublication%2FRatioChangeReverseStockSplit%2F10963_2023Oct31_16211422.pdf
[trvg-report]: https://www.sec.gov/Archives/edgar/data/1683825/000168382524000009/trvg-20231231.htm
[biti24]: https://www.proshares.com/press-releases/proshares-announces-etf-share-splits3
[biti26]: https://www.proshares.com/press-releases/proshares-announces-share-splits
[bito]: https://www.proshares.com/our-etfs/strategic/bito
[biti-isin]: https://www.novobanco.pt/content/dam/novobancopublicsites/docs/pdfs/informacao-investidor/Cripto_assets.pdf.coredownload.inline.pdf#page=3
[seth]: https://www.proshares.com/press-releases/proshares-announces-etf-share-splits5
[names]: https://www.sec.gov/Archives/edgar/data/1174610/000119312526057118/f44116d1.htm
