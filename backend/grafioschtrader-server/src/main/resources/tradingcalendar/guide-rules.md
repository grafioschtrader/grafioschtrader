# Grafioschtrader (GT): how to write trading calendar rules

This guide describes the rule sets with which GT calculates the days on which a
stock exchange is closed. It is part of GT and fits the rule engine of the same
version. An AI assistant that is connected to GT gets it from the tool
`get_trading_calendar_rule_guide`.

GT decides whether rules are right, not reading them: check every draft with
`check_trading_calendar_rule_set` against the days the exchange published.

---

## 1  What a rule set is for

GT needs to know on which weekdays an exchange is closed. Otherwise a missing
price on a holiday looks like a gap. A rule set calculates these days for many
years. It is written once for an exchange and can be used by any number of
exchanges with the same calendar.

These days need no rule:

- Saturday and Sunday. GT has no trading sessions on a weekend.
- 1 January and 25 December. They are closed for every exchange in GT. Naming
  them does no harm and makes the rule set complete.

Only full closures count. A day with shortened trading is a trading day.

## 2  The fields

### 2.1  Top level

| Field | Meaning |
|---|---|
| `note` | Free text about sources, gaps and yearly work, see section 10 |
| `authoritativeFrom` | First year the rules are right for. Leave it out for no lower bound |
| `authoritativeThrough` | Last year the rules are right for. Leave it out for no upper bound |
| `rules` | The list of rules |
| `additionalClosures` | Single dates that are closed without a rule |
| `openDates` | Single dates on which a rule closes although the exchange was open |

### 2.2  Rules

Every rule has a `name`, for example `GoodFriday`, and a `type`:

| `type` | Required fields | Example |
|---|---|---|
| `FIXED` | `month`, `day` | 1 May |
| `NTH_WEEKDAY` | `month`, `nth`, `dayOfWeek` | Third Monday in January; `nth: -1` is the last one of the month |
| `WEEKLY` | `dayOfWeek` | Every Friday, see section 8 |
| `EASTER_RELATIVE` | `offset` | Days from the western Easter Sunday: -2 Good Friday, 1 Easter Monday, 39 Ascension, 50 Whit Monday, 60 Corpus Christi |
| `ORTHODOX_EASTER_RELATIVE` | `offset` | The same from the Orthodox Easter Sunday |
| `HIJRI` | `month`, `day` | An Islamic date, see section 5 |
| `EXPLICIT_DATES` | `dates` | A list of dates, see section 4 |

Optional fields of a rule:

| Field | Meaning |
|---|---|
| `validFrom`, `validTo` | First and last year of the holiday, both included |
| `observance` | What happens when the holiday falls on a weekend, see below |
| `halfDay` | `true`: trading is only shortened, see section 9 |
| `offsetTolerance` | Only for `HIJRI`, see section 5 |

Write weekdays in English and upper case (`MONDAY`), dates as `yyyy-MM-dd`.
29 February and a fifth weekday of a month give no closure in years without
them.

### 2.3  Observance

| `observance` | Saturday | Sunday |
|---|---|---|
| `NONE` (default) | no closure | no closure |
| `NEAREST_WEEKDAY` | Friday before | Monday after |
| `SUNDAY_TO_MONDAY` | no closure | Monday after |
| `NEXT_MONDAY` | Monday after | Monday after |
| `NEXT_WEEKDAY` | Monday after | Monday after |

Two holidays that fall on the same weekend both move to Monday. If the exchange
then closes on Tuesday as well, as in London after Christmas, add the Tuesdays
to `additionalClosures`.

## 3  From a published list to rules

1. Collect the lists of several years from the exchange itself, as many as it
   still offers.
2. Look for the pattern of each holiday: the same date, the same weekday of a
   month, a fixed distance from Easter.
3. Derive `observance` from a year in which the holiday fell on a weekend. If
   no list shows such a year, say so in the `note` instead of guessing.
4. Look for holidays that appear or disappear from a certain year on. Set
   `validFrom` or `validTo`.
5. Enter single exceptions, such as a day of mourning or a storm, in
   `additionalClosures`. Enter days on which the exchange was open in spite of a
   rule in `openDates`.
6. Check the draft with every list you have. Never adapt the published list to
   the rules. If they differ, read the source again and then correct the rules.

Some exchanges publish no list of a whole year, only notices on single holidays.
Such a notice is no published year for the check, because its other holidays
would appear as differences. Use it for the rules, write its address into the
`note`, and write next to it what is assumed. No tool can save such a set. Give
the user the YAML: the user can enter it in GT and decides whether the
assumptions are good enough. Limit the range to the years for which they hold.

## 4  Holidays that cannot be calculated

The Lunar New Year and other lunisolar festivals, equinoxes, bridge days, days
fixed by a government each year, and elections have no rule type. Enumerate the
published dates, either in an `EXPLICIT_DATES` rule per year or festival, or in
`additionalClosures`.

Set `authoritativeThrough` to the last year that is completely published. Never
extrapolate. A year outside the range is better than a year with missing
holidays, because GT then shows that the year still has to be added.

Dates in an `EXPLICIT_DATES` rule are inherited by sets that extend this one,
`additionalClosures` are not.

## 5  Islamic holidays

The begin of an Islamic month depends on the sighting of the moon, and exchanges
close for several days around the festivals. Enumerate the published dates.

A `HIJRI` rule converts the date arithmetically (month 10, day 1 is Eid al-Fitr;
month 12, day 10 is Eid al-Adha) and can be off by a day or two.
`offsetTolerance: 1` closes the day before and after as well, which is usually
wrong for two of three days.

## 6  Earlier years

Outside the authoritative range GT treats every weekday as a trading day, apart
from the global holidays. So a range that starts late is not harmless.

A rule may reach back further than your lists when a source shows since when the
holiday applies. If nothing shows it, ask the user to choose: limit the set with
`authoritativeFrom`, or assume that the rules applied before. Write the
assumption in the `note`.

A holiday that `observance` moves across New Year still closes its day when only
one of the two years is in the range.

## 7  Extending another rule set

If a venue follows the calendar of another exchange, extend the set of that
exchange (`idExtendsRuleSet`) instead of copying its rules.

- The rules are inherited. Own rules are added to them.
- `additionalClosures` and `openDates` are **not** inherited. Repeat those that
  apply here as well.
- An own rule never replaces an inherited one, not even with the same name.
  `validTo` in the own set has no effect on an inherited rule.
- An inherited closure can only be cancelled by date, with `openDates`. If a
  venue deviates permanently, write its own rules instead of extending.
- The range is the common part of both sets. To add a year, extend the parent
  first.

## 8  Another weekend

Where the exchange closes on Friday instead of Sunday, a `WEEKLY` rule closes
every Friday. Published holiday lists do not mention these days, so nothing but
the trading hours of the exchange confirms such a rule. A session that was held
on such a day belongs in `openDates`.

## 9  Shortened trading

A day on which the exchange closes early is a trading day. Describe it with
`halfDay: true` in a rule, or leave it out. Never put it in the published
closures of the check.

## 10  The note

The next person who adds a year reads only this text. Write into it:

- the address of each source and the date on which you read it,
- what is missing or assumed,
- what has to be added every year, and where it is published.

---

## 11  Examples

The names, holidays and addresses are invented.

### 11.1  Calculable holidays

```yaml
note: >
  Source: https://www.exchange.example/calendar, read on 2027-01-04, lists of 2022 to 2027. Founders Day is a holiday
  since 2015 according to the annual report of that year. 12 June 2023 was a day of mourning. The years before 2022
  rest on the assumption that the other holidays applied unchanged.
rules:
  - {name: NewYear, type: FIXED, month: 1, day: 1, observance: NEXT_MONDAY}
  - {name: FoundersDay, type: NTH_WEEKDAY, month: 2, nth: 3, dayOfWeek: MONDAY, validFrom: 2015}
  - {name: GoodFriday, type: EASTER_RELATIVE, offset: -2}
  - {name: EasterMonday, type: EASTER_RELATIVE, offset: 1}
  - {name: NationalDay, type: FIXED, month: 8, day: 9, observance: SUNDAY_TO_MONDAY}
  - {name: Christmas, type: FIXED, month: 12, day: 25}
  - {name: ChristmasEve, type: FIXED, month: 12, day: 24, halfDay: true}
additionalClosures:
  - 2023-06-12
```

### 11.2  Holidays that are announced every year

```yaml
authoritativeFrom: 2026
authoritativeThrough: 2027
note: >
  Source: https://www.exchange.example/holidays, read on 2027-01-04. The exchange publishes the festival dates of the
  next year in December. Add them as a new rule and raise authoritativeThrough.
rules:
  - {name: LabourDay, type: FIXED, month: 5, day: 1}
  - name: Festivals2026
    type: EXPLICIT_DATES
    dates: [2026-02-17, 2026-02-18, 2026-09-25]
  - name: Festivals2027
    type: EXPLICIT_DATES
    dates: [2027-02-08, 2027-02-09, 2027-09-15]
```

### 11.3  A venue that follows another exchange

With `idExtendsRuleSet` set to the rule set of the other exchange:

```yaml
note: >
  Source: https://www.venue.example/trading-hours, read on 2027-01-04. Follows the main exchange, but traded on
  17 February 2025 and was closed for a system migration on 3 November 2025.
additionalClosures:
  - 2025-11-03
openDates:
  - 2025-02-17
```
