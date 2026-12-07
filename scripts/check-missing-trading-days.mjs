#!/usr/bin/env node
/**
 * Read-only check of the days the period performance report cannot value. Nothing is written — every statement is a
 * SELECT.
 *
 *   node scripts/check-missing-trading-days.mjs --user=grafioschtrader --password=... \
 *        --database=grafioschtrader [--tenant=7] [--limit=20]
 *
 * The date picker, the PDF and the dashboard card *Last trading days* take the blocked days from the gaps of
 * `hold_daily_total` (PeriodHoldingsLoader.loadUnvaluedTradingDays) instead of the missing-quote queries
 * `getMissingsQuoteDaysByTenant` / `…ByPortfolio`. This script reproduces that set for every computed tenant and each
 * of its portfolios and checks two things:
 *
 * 1. Old against new. Every day on which the two sets differ is decided by the live period holdings query
 *    (`getPeriodHoldingsByTenant` / `…ByPortfolio`), which is what the report itself runs. A difference is fine when
 *    the new set agrees with the live query; a day the new set gets wrong is a defect.
 * 2. The view *Missing EOD* explains every blocked day. Per tenant, the days with a row of
 *    `getMissingQuotesForSecurityByTenantAndPeriod`, holidays removed, must equal the blocked days. A blocked day
 *    without such a row is a condition of the report the view does not cover; a day with a row that is not blocked
 *    is one the view calls missing although the report values it.
 *
 * The SQL of the named queries is read from jpa-named-queries.properties, so the script always checks the queries the
 * server runs. "Yesterday" is the day before CURDATE() of the database session.
 *
 * Exit code 0 = no defects, 1 = defects found, >1 = the script itself failed.
 *
 * Environment overrides
 *   GT_MYSQL_BIN   Path to the mariadb/mysql CLI (default: `mariadb`/`mysql` on PATH, then
 *                  C:\xampp\mysql\bin\mysql.exe on Windows) — same convention as check-hold-tables.mjs.
 */

import { spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import path from 'node:path';
import process from 'node:process';
import { fileURLToPath } from 'node:url';

const IS_WIN = process.platform === 'win32';
const NAMED_QUERIES = path.resolve(path.dirname(fileURLToPath(import.meta.url)),
  '../backend/grafioschtrader-server/src/main/resources/META-INF/jpa-named-queries.properties');

function fail(msg) {
  console.error(`check-missing-trading-days: ${msg}`);
  process.exit(2);
}

function parseArgs() {
  const args = {};
  for (const a of process.argv.slice(2)) {
    const m = /^--([^=]+)(?:=(.*))?$/.exec(a);
    if (!m) {
      fail(`Unrecognized argument: ${a} (expected --key=value)`);
    }
    args[m[1]] = m[2] === undefined ? 'true' : m[2];
  }
  for (const req of ['user', 'password', 'database']) {
    if (!args[req]) {
      fail(`Missing required argument --${req}=...`);
    }
  }
  return args;
}

/** Same client resolution as scripts/check-hold-tables.mjs. */
function findMysqlClient(explicit) {
  const usable = bin => {
    try {
      return spawnSync(bin, ['--version'], { stdio: 'ignore' }).status === 0;
    } catch {
      return false;
    }
  };
  const tried = [];
  for (const candidate of [explicit, process.env.GT_MYSQL_BIN, 'mariadb', 'mysql'].filter(Boolean)) {
    if (usable(candidate)) {
      return candidate;
    }
    tried.push(candidate);
  }
  const xampp = 'C:\\xampp\\mysql\\bin\\mysql.exe';
  if (IS_WIN && existsSync(xampp)) {
    return xampp;
  }
  tried.push(xampp);
  fail(`No MariaDB/MySQL client found. Tried: ${tried.join(', ')}. Set GT_MYSQL_BIN or --mysql-bin.`);
}

/** Runs one SELECT and returns the first column of every row as a string. The password goes through the environment. */
function column(ctx, label, sql) {
  const result = spawnSync(ctx.client,
    ['--user=' + ctx.user, '--database=' + ctx.database, '--batch', '--raw', '--skip-column-names',
      '--execute=' + sql],
    { env: { ...process.env, MYSQL_PWD: ctx.password, MARIADB_PWD: ctx.password }, encoding: 'utf8',
      maxBuffer: 512 * 1024 * 1024 });
  if (result.error) {
    fail(`[${label}] mysql invocation failed: ${result.error.message}`);
  }
  if (result.status !== 0) {
    fail(`[${label}] mysql exited with ${result.status}:\n${result.stderr}`);
  }
  return result.stdout.split(/\r?\n/).filter(line => line.trim() !== '').map(line => line.split('\t')[0]);
}

function scalar(ctx, label, sql) {
  const value = column(ctx, label, sql)[0];
  return value === undefined || value === 'NULL' ? null : value;
}

/** Reads the named queries the checks need; every query is a single line of the properties file. */
function readNamedQueries() {
  const queries = {};
  for (const line of readFileSync(NAMED_QUERIES, 'utf8').split(/\r?\n/)) {
    const m = /^([A-Za-z]+\.[A-Za-z]+)=(.*)$/.exec(line);
    if (m) {
      queries[m[1]] = m[2];
    }
  }
  return queries;
}

/** Replaces the positional parameters ?1, ?2, … by SQL literals. */
function bind(sql, ...params) {
  return sql.replace(/\?(\d+)/g, (_, n) => {
    const value = params[Number(n) - 1];
    return typeof value === 'number' ? String(value) : `'${value}'`;
  });
}

function addDays(day, n) {
  const d = new Date(`${day}T00:00:00Z`);
  d.setUTCDate(d.getUTCDate() + n);
  return d.toISOString().slice(0, 10);
}

const maxDay = (a, b) => (a > b ? a : b);
const minDay = (a, b) => (a < b ? a : b);

/** The context of one scope: the tenant total (idPortfolio null) or one portfolio. */
function scopeSql(q, idTenant, idPortfolio) {
  const p = idPortfolio == null;
  return {
    label: p ? `tenant ${idTenant}` : `portfolio ${idPortfolio} (tenant ${idTenant})`,
    zeroBase: bind(q[`HoldSecurityaccountSecurity.getZeroBaseDateBy${p ? 'Tenant' : 'Portfolio'}`],
      p ? idTenant : idPortfolio),
    firstHold: `SELECT MIN(from_hold_date) FROM hold_securityaccount_security WHERE ${
      p ? `id_tenant = ${idTenant}` : `id_portfolio = ${idPortfolio}`}`,
    holidays: `SELECT x.holdDate FROM (${bind(q[`HoldSecurityaccountSecurity.getCombinedHolidayOfHoldingsBy${
      p ? 'Tenant' : 'Portfolio'}`], p ? idTenant : idPortfolio)}) x`,
    oldMissing: `SELECT x.trading_date FROM (${bind(q[`HoldSecurityaccountSecurity.getMissingsQuoteDaysBy${
      p ? 'Tenant' : 'Portfolio'}`], p ? idTenant : idPortfolio)}) x`,
    firstStored: `SELECT MIN(hold_date) FROM hold_daily_total WHERE id_tenant = ${idTenant} AND ${
      p ? 'id_portfolio IS NULL' : `id_portfolio = ${idPortfolio}`}`,
    stored: (from, to) => `SELECT hold_date FROM hold_daily_total WHERE id_tenant = ${idTenant} AND ${
      p ? 'id_portfolio IS NULL' : `id_portfolio = ${idPortfolio}`} AND hold_date BETWEEN '${from}' AND '${to}'`,
    live: (from, to) => `SELECT x.date FROM (${bind(q[`HoldSecurityaccountSecurity.getPeriodHoldingsBy${
      p ? 'Tenant' : 'Portfolio'}`], p ? idTenant : idPortfolio, from, to)}) x`
  };
}

/** The trading days of a range. */
function tradingDays(ctx, from, to) {
  return column(ctx, 'trading days',
    `SELECT trading_date FROM trading_days_plus WHERE trading_date BETWEEN '${from}' AND '${to}'`);
}

/** The trading days of a range that are no holiday and not valued. */
function gaps(days, holidays, valued) {
  return days.filter(d => !holidays.has(d) && !valued.has(d));
}

/**
 * Reproduces PeriodHoldingsLoader.loadUnvaluedTradingDays: stored gaps between the first stored day and the first
 * day that may be outdated, live gaps before and after.
 */
function newBlockedDays(ctx, s, first, yesterday, holidays, currentBefore) {
  const firstStored = scalar(ctx, s.label, s.firstStored);
  if (firstStored == null || currentBefore == null) {
    return null;
  }
  const from = addDays(first, 1);
  const blocked = new Set();
  if (from > yesterday) {
    return blocked;
  }
  const liveGaps = (a, b) => gaps(tradingDays(ctx, a, b), holidays, new Set(column(ctx, s.label, s.live(a, b))));
  const storedFrom = maxDay(from, firstStored);
  if (from < storedFrom) {
    liveGaps(from, minDay(addDays(storedFrom, -1), yesterday)).forEach(d => blocked.add(d));
  }
  const storedTo = minDay(addDays(currentBefore, -1), yesterday);
  if (storedTo >= storedFrom) {
    gaps(tradingDays(ctx, storedFrom, storedTo), holidays, new Set(column(ctx, s.label, s.stored(storedFrom,
      storedTo)))).forEach(d => blocked.add(d));
  }
  const liveFrom = maxDay(currentBefore, storedFrom);
  if (liveFrom <= yesterday) {
    liveGaps(liveFrom, yesterday).forEach(d => blocked.add(d));
  }
  return blocked;
}

/** Decides the given days with the live period holdings query; returns those the live query cannot value. */
function liveUnvalued(ctx, s, days, holidays) {
  if (days.length === 0) {
    return new Set();
  }
  const sorted = [...days].sort();
  const valued = new Set(column(ctx, s.label, s.live(sorted[0], sorted[sorted.length - 1])));
  return new Set(sorted.filter(d => !holidays.has(d) && !valued.has(d)));
}

function checkScope(ctx, q, idTenant, idPortfolio, yesterday, currentBefore, report) {
  const s = scopeSql(q, idTenant, idPortfolio);
  const first = scalar(ctx, s.label, s.zeroBase) ?? scalar(ctx, s.label, s.firstHold);
  if (first == null) {
    return null;
  }
  const holidays = new Set(column(ctx, s.label, s.holidays));
  const blocked = newBlockedDays(ctx, s, first, yesterday, holidays, currentBefore);
  if (blocked == null) {
    report.push({ scope: s.label, note: 'no stored rows, the old query stays in use' });
    return null;
  }
  const inRange = d => d > first && d <= yesterday && !holidays.has(d);
  const old = new Set(column(ctx, s.label, s.oldMissing).filter(inRange));
  const onlyNew = [...blocked].filter(d => !old.has(d));
  const onlyOld = [...old].filter(d => !blocked.has(d));
  const live = liveUnvalued(ctx, s, [...onlyNew, ...onlyOld], holidays);
  const defects = [...onlyNew.filter(d => !live.has(d)), ...onlyOld.filter(d => live.has(d))].sort();
  report.push({ scope: s.label, blocked: blocked.size, old: old.size, onlyNew: onlyNew.length,
    onlyOld: onlyOld.length, defects });
  return { first, holidays, blocked };
}

/** Compares the blocked days of a tenant with the days the view of missing end-of-day prices lists. */
function checkMissingView(ctx, q, idTenant, scope, yesterday) {
  const from = addDays(scope.first, 1);
  if (from > yesterday) {
    return { unexplained: [], notBlocked: [] };
  }
  const sql = `SELECT DISTINCT x.tradingDate FROM (${bind(
    q['HoldSecurityaccountSecurity.getMissingQuotesForSecurityByTenantAndPeriod'], idTenant, from, yesterday)}) x`;
  const listed = new Set(column(ctx, `missing view tenant ${idTenant}`, sql).filter(d => !scope.holidays.has(d)));
  return {
    unexplained: [...scope.blocked].filter(d => !listed.has(d)).sort(),
    notBlocked: [...listed].filter(d => !scope.blocked.has(d)).sort()
  };
}

function main() {
  const args = parseArgs();
  const ctx = { client: findMysqlClient(args['mysql-bin']), user: args.user, password: args.password,
    database: args.database };
  const limit = Number(args.limit ?? 20);
  const q = readNamedQueries();
  const yesterday = scalar(ctx, 'yesterday', 'SELECT CURDATE() - INTERVAL 1 DAY');
  const tenants = column(ctx, 'tenants', `SELECT id_tenant FROM hold_daily_total_state${
    args.tenant ? ` WHERE id_tenant = ${Number(args.tenant)}` : ''} ORDER BY id_tenant`).map(Number);
  let defectCount = 0;
  const show = days => days.slice(0, limit).join(', ') + (days.length > limit ? `, … (${days.length})` : '');

  for (const idTenant of tenants) {
    const recalcFromDate = scalar(ctx, `state ${idTenant}`,
      `SELECT recalc_from_date FROM hold_daily_total_state WHERE id_tenant = ${idTenant}`);
    const checked = scalar(ctx, `state ${idTenant}`,
      `SELECT quote_checked_time FROM hold_daily_total_state WHERE id_tenant = ${idTenant}`);
    let currentBefore = recalcFromDate;
    if (checked != null) {
      const changed = scalar(ctx, `changed quotes ${idTenant}`,
        bind(q['HoldDailyTotal.getEarliestChangedQuoteDateByTenant'], idTenant, checked));
      currentBefore = changed != null && changed < currentBefore ? changed : currentBefore;
    }
    const report = [];
    const tenantScope = checkScope(ctx, q, idTenant, null, yesterday, currentBefore, report);
    const portfolios = column(ctx, `portfolios ${idTenant}`,
      `SELECT id_portfolio FROM portfolio WHERE id_tenant = ${idTenant} ORDER BY id_portfolio`).map(Number);
    for (const idPortfolio of portfolios) {
      checkScope(ctx, q, idTenant, idPortfolio, yesterday, currentBefore, report);
    }
    for (const r of report) {
      if (r.note) {
        console.log(`${r.scope}: ${r.note}`);
        continue;
      }
      defectCount += r.defects.length;
      console.log(`${r.scope}: ${r.blocked} blocked, old query ${r.old}, only new ${r.onlyNew}, only old ${
        r.onlyOld}, defects ${r.defects.length}${r.defects.length ? ` [${show(r.defects)}]` : ''}`);
    }
    if (tenantScope) {
      const view = checkMissingView(ctx, q, idTenant, tenantScope, yesterday);
      defectCount += view.unexplained.length + view.notBlocked.length;
      console.log(`tenant ${idTenant} missing EOD view: unexplained blocked days ${view.unexplained.length}${
        view.unexplained.length ? ` [${show(view.unexplained)}]` : ''}, listed but valued ${view.notBlocked.length}${
        view.notBlocked.length ? ` [${show(view.notBlocked)}]` : ''}`);
    }
  }
  console.log(defectCount === 0 ? 'No defects.' : `${defectCount} defect day(s).`);
  process.exit(defectCount === 0 ? 0 : 1);
}

main();
