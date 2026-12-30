# Grafioschtrader (GT): how to write a CSV import template

This guide describes how an import template for CSV files is written. It is
part of GT and fits the parser of the same version. An AI assistant that is
connected to GT gets it from the tool `get_import_template_guide`.

Whether a template works is decided by GT, not by reading it: check every
draft with `check_import_template`, with the header line and some data lines
of the file. Take the lines unchanged, as a text editor shows them. A
spreadsheet program changes dates, numbers and separators when it saves.

---

## 1  What a CSV Template Does

The file is an export of a bank or trading platform. Its first line holds the
column headers, every further line one booking. The template says which column
holds which field of GT and how dates, numbers and transaction types are
written.

- One template covers one layout of an export. It normally contains all
  transaction types of that export.
- The user chooses the template when importing a CSV file. Unlike with PDF, GT
  does not look for a matching one.
- An export in another language has other headers and other words. It needs
  its own template with its own `templateId`.
- The delimiter is one text that separates the fields. Quotation marks around
  a field are not removed, and a delimiter inside a field is not recognized.
  Tell the user when the file needs that: such a file cannot be imported with
  a template.

**Not for every platform:** GT reads the files of some platforms with rules of
its own that the template does not show, at present those of DEGIRO. The
finding `OWN_CSV_IMPORT` says so. Such a template can neither be checked nor
saved by an assistant.

---

## 2  Structure

```
field=column header
field=column header
[END]
key=value
key=value
```

Before `[END]` there is one line per column that is read, after it the
configuration.

- The header must be written exactly as in the file, including upper and lower
  case. Only spaces around it are ignored.
- Every header in the template must exist in the file, otherwise the import is
  refused. So do not assign a column that is sometimes missing.
- Columns that are not assigned are left out. The order of the columns does
  not matter.
- A header may occur only once in the file if the template uses it. It must
  not contain `=`.
- One field per column and one column per field.

The whole template has at most 4096 characters.

---

## 3  Field Reference

Mandatory for every booking are the date, `transType`, `cac` and `ta`. A
buy, a sale or a dividend also needs `units`, `quotation` and a column that
identifies the security.

| Field | Content |
|-------|---------|
| `datetime` | Date of the transaction, with or without the time, in the format of `dateFormat` |
| `date` | Date, when the file has the time in another column |
| `time` | Time, together with `date`, in the format of `timeFormat` |
| `exdiv` | Ex-dividend date |
| `transType` | Word for the kind of booking, assigned with the configuration `transType` |
| `isin` | ISIN of the security, the best way to identify it |
| `symbol` | Ticker symbol, when there is no ISIN |
| `sn` | Name of the security, only shown to the user |
| `units` | Quantity, for a bond the nominal value |
| `quotation` | Price per unit, for a dividend the amount per unit |
| `cin` | Currency of the security |
| `cac` | Currency of the cash account that is debited or credited |
| `cex` | Exchange rate from `cin` to `cac` |
| `ac` | Accrued interest of a bond |
| `tc1` | Transaction cost |
| `tc2` | Second transaction cost |
| `tc3` | Third transaction cost |
| `cct` | Currency of the costs, when it differs from the account |
| `reduce` | Reduction of the transaction costs |
| `tt1` | Tax |
| `tt2` | Second tax |
| `ta` | Total amount, as it is booked on the cash account |
| `per` | Sign for a price in percent, see `bond` for the usual case |
| `sf1` | Free text without a meaning of its own, for example for `ignoreLineByFieldValue` |
| `order` | Number of the order that joins several lines, see chapter 5 |

GT calculates `units` times `quotation` with accrued interest, costs, taxes and
exchange rate, and compares the result with `ta`. The signs in the file do not
matter for this, because the transaction type determines the direction.

An empty field counts as not present. A line without a date and without `ta`
cannot become a transaction.

---

## 4  Configuration Reference

One `key=value` per line. Only the keys listed here exist.

### 4.1 `templateId` (mandatory)

A whole number that identifies the template within its template group. It must
not be used by another CSV template of the group. It is not the id under which
GT stores the template (`idImportTemplate`).

```
templateId=1
```

### 4.2 `delimiterField` (mandatory)

What separates the fields of a line, usually one character.

```
delimiterField=;
```

### 4.3 `dateFormat` (mandatory)

Java `DateTimeFormatter` pattern for `datetime`, or for `date`. If the column
of `datetime` contains the time, the pattern contains it too.

```
dateFormat=dd.MM.yyyy HH:mm
dateFormat=yyyy-MM-dd
```

`HH` is the hour from 0 to 23, `hh` with `a` the hour with AM or PM.

### 4.4 `timeFormat` (mandatory with the field `time`)

```
timeFormat=HH:mm:ss
```

### 4.5 `transType` (mandatory, one or more lines)

Assigns the words in the column `transType` to the transaction types of GT:
`transType=GT_TYPE|word1,word2`. Several lines with the same type are allowed.
The word must be the whole content of the column, written exactly like in the
file. A line with a word that is not assigned becomes an error.

| Type | Meaning |
|------|---------|
| `ACCUMULATE` | Buy |
| `REDUCE` | Sale or redemption |
| `DIVIDEND` | Dividend or interest of a security |
| `FINANCE_COST` | Finance cost of a margin position; `units` is the number of days |
| `DEPOSIT` | Deposit to the cash account |
| `WITHDRAWAL` | Withdrawal from the cash account |
| `INTEREST_CASHACCOUNT` | Interest of the cash account |
| `FEE` | Fee without a security, for example for the custody account |

```
transType=ACCUMULATE|Kauf
transType=REDUCE|Verkauf,Rückzahlung
```

### 4.6 `overRuleSeparators` (recommended)

Thousands separators and decimal separator of the numbers. Without this line
GT uses the locale of the user, so the same file is read differently by
different users. Format: `overRuleSeparators=LOCALE<thousands|decimal>`, with
`All` for all users. Several thousands separators may be listed one after the
other, or none.

```
overRuleSeparators=All<’'|.>
overRuleSeparators=All<|,>
```

### 4.7 `bond` (optional)

Field and sign that mark a price in percent, usually of a bond. With this line
a quotation `98.5%` is read as 98.5 percent of the nominal value.

```
bond=quotation|%
```

### 4.8 `ignoreLineByFieldValue` (optional)

Leaves out lines by the value of a field: `ignoreLineByFieldValue=field||value`.
The value is a regular expression that must match the whole content of the
column. Only one line per field is allowed, so put several values into one
expression. The field must be assigned to a column; use `sf1` for a column
that has no other meaning.

```
ignoreLineByFieldValue=ta||-
ignoreLineByFieldValue=sf1||(?:Cancelled|Pending)
```

Tell the user which lines are left out and why. Never use it to hide a line
that cannot be read.

### 4.9 `otherFlagOptions` (optional)

Options, separated by `|`.

| Option | Description |
|------|-------------|
| `BOND_QUOTATION_CORRECTION` | The file shows the yearly interest rate although the bond pays more than once a year. |
| `BOND_ADJUST_UNITS_AND_QUOTATION_WHEN_UNITS_EQUAL_ONE` | Interest of a bond is listed with the quantity 1. GT takes the quantity from the purchase. |
| `CASH_SECURITY_CURRENCY_MISMATCH_BUT_EXCHANGE_RATE` | A dividend was paid in another currency than that of the security, and the file has no exchange rate. |
| `BASE_CURRENCY_MAYBE_INVERSE` | The exchange rate may be given in the other direction. |
| `NO_TAX_ON_DIVIDEND_INTEREST` | Dividends and interest are not marked as subject to tax. |
| `DIVIDEND_UNITS_FROM_HOLDINGS` | A dividend without a quantity takes it from the holding on the day before `exdiv`. |

### 4.10 `ignoreTaxOnDivInt` (optional)

The word of the column `transType` whose dividends are not subject to tax. The
word must also be assigned with `transType`.

```
ignoreTaxOnDivInt=Kapitalgewinn
```

### 4.11 `calcRounding` (optional)

Largest difference between the calculated and the printed total that counts as
rounding of the platform, with exceptions by currency of the account.

```
calcRounding=0.01,JPY=1
```

Never hide a missing fee, tax or exchange rate with it: find the column.

### 4.12 `quotationDecimals` (optional)

Number of decimal places to which the platform rounds the price or the
dividend per unit, from 0 to 8. When the calculation does not match, GT
calculates the price back from `ta`. It uses the result only if it rounds to
the printed price. Not together with `BOND_QUOTATION_CORRECTION`.

```
quotationDecimals=2,JPY=0
```

### 4.13 `templatePurpose` (mandatory)

What the template is for, at most 50 characters. The user chooses the template
by this text.

```
templatePurpose=Transaction export
```

There is one more key, `bookingText`. Only the reader for the account
statement of DEGIRO uses it; do not use it elsewhere.

---

## 5  Several Lines for One Transaction

Without the field `order` every line becomes its own import position. With it,
lines with the same number belong together, for example the partial executions
of an order:

- Quantities, amounts, costs and taxes are added up, and the price becomes the
  average. The first line provides everything else.
- Only lines of the same day are joined, and only if no line of another day is
  between them. So the file must be sorted by date.
- A line without a number, or with a number of zeros only, stands alone.
- Two account bookings with the same number, one deposit and one withdrawal,
  become a transfer between two cash accounts. GT calculates the exchange rate
  from the two amounts.

Assign `order` only to a column that has this meaning. A running number that
is different on every line is of no use, and a customer number would join
everything of a day.

---

## 6  Workflow

1. Ask the user for the header line and for one or two lines of every kind of
   booking: buy, sale, dividend, interest, fee, deposit, transfer. Ask them to
   replace names and account numbers without changing separators.
2. Look at `list_import_templates`. A template for this export may exist and
   only need a correction. The numbers for `templateId` that are taken are in
   the CSV templates of the group.
3. Find the delimiter, the date format and the separators of the numbers. A
   number like `1,234` is ambiguous: compare with units times price.
4. Assign the columns. If there are several amounts, `ta` is the one in the
   currency of the cash account, and `cac` is that currency.
5. Collect all words of the column for the kind of booking and assign them.
   Ask the user for further words that do not occur in the lines you have.
6. Check the draft with `check_import_template`. Compare every value with the
   file and show the positions to the user.
7. A difference between the calculated and the printed amount means that a
   column for costs, taxes, accrued interest or the exchange rate is missing or
   wrong.
8. Show the complete template. After the user agreed, save it with
   `create_import_template` or `update_import_template`.

---

## 7  Example

A Swiss platform exports buys, sales, dividends and account bookings into one
file. The data is fictitious.

### The file

```
Datum;Auftrag;Art;Name;ISIN;Anzahl;Preis;Kosten;Steuern;Status;Betrag;Währung;Saldo
02.05.2023 09:31;4711;Kauf;Beispiel AG;CH0012032048;10;250.50;5.00;1.90;OK;-2'511.90;CHF;7'488.10
02.05.2023 09:32;4711;Kauf;Beispiel AG;CH0012032048;5;251.00;;0.95;OK;-1'255.95;CHF;6'232.15
15.06.2023 00:00;;Dividende;Beispiel AG;CH0012032048;15;9.50;;49.88;OK;92.62;CHF;6'324.77
30.06.2023 00:00;;Depotgebühr;;;;;;;OK;-25.00;CHF;6'299.77
30.06.2023 00:00;;Kauf;Beispiel AG;CH0012032048;1;240.00;5.00;;Storniert;-245.00;CHF;6'299.77
```

### The template

```
datetime=Datum
order=Auftrag
transType=Art
sn=Name
isin=ISIN
units=Anzahl
quotation=Preis
tc1=Kosten
tt1=Steuern
sf1=Status
ta=Betrag
cac=Währung
[END]
templatePurpose=Transaktionsexport
templateId=1
delimiterField=;
dateFormat=dd.MM.yyyy HH:mm
transType=ACCUMULATE|Kauf
transType=REDUCE|Verkauf
transType=DIVIDEND|Dividende
transType=FEE|Depotgebühr
overRuleSeparators=All<’'|.>
ignoreLineByFieldValue=sf1||Storniert
```

### What GT makes of it

- Lines 2 and 3 have the same order number on the same day and become one buy
  of 15 units with a total of 3767.85.
- Line 4 is a dividend of 142.50 minus 49.88 tax, 92.62 in total.
- Line 5 is a fee without a security.
- Line 6 is left out because of `ignoreLineByFieldValue`.
- `Saldo` is not assigned and is ignored.

---

## 8  Checklist

- Every header is copied from the file and occurs there exactly once.
- `templateId`, `delimiterField`, `dateFormat`, `templatePurpose` and at least
  one `transType` are present.
- Every word of the column for the kind of booking is assigned or its lines
  are left out on purpose.
- `overRuleSeparators` is set for all users.
- `order` joins only what belongs together.
- The check of GT shows no `ERROR`, and every value was compared with the file.
- The template contains no name, no address and no account number.
