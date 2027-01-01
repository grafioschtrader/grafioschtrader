-- Mirrors V0_41_5__trading_calendar_rules_2027.sql.
-- Holidays of the year 2027 that are only announced year by year, and the missing year 2028 of the global calendar.
-- SECTION-BEGIN trading_calendar_rules_2027
-- A rule set is changed only as long as it still contains the delivered entries. One that a user has already extended
-- stays as it is. The line breaks are written as \n, because the line ends of this file depend on the checkout.

-- Shanghai, also inherited by Shenzhen: notice of the Shanghai Stock Exchange of 2026-12-23.
UPDATE trading_calendar_rule_set
SET rule_yaml = REPLACE(REPLACE(rule_yaml, 'authoritativeThrough: 2026', 'authoritativeThrough: 2027'), '2026-10-07]',
    CONCAT('2026-10-07]\n  - name: SseSchedule2027\n    type: EXPLICIT_DATES\n',
      '    dates: [2027-01-01, 2027-02-05, 2027-02-08, 2027-02-09, 2027-02-10, 2027-02-11, 2027-02-12,\n',
      '            2027-04-05, 2027-05-03, 2027-05-04, 2027-05-05, 2027-06-09, 2027-09-15, 2027-10-01,\n',
      '            2027-10-04, 2027-10-05, 2027-10-06, 2027-10-07]')),
  version = version + 1
WHERE mic = 'XSHG' AND LOCATE('authoritativeThrough: 2026', rule_yaml) > 0 AND LOCATE('2026-10-07]', rule_yaml) > 0
  AND LOCATE('2027-', rule_yaml) = 0;

-- Bombay: BSE notice 20261222-8 and NSE circular CMTR78111, both of 2026-12-22. Good Friday comes from the rule.
UPDATE trading_calendar_rule_set
SET rule_yaml = REPLACE(REPLACE(REPLACE(rule_yaml, 'authoritativeThrough: 2026', 'authoritativeThrough: 2027'),
    'exceptions are listed below as additionalClosures and openDates.',
    'exceptions are listed below as additionalClosures and openDates. 2027: BSE notice 20261222-8 of 2026-12-22.'),
    '\n  - 2026-12-25',
    CONCAT('\n  - 2026-12-25\n  - 2027-01-26\n  - 2027-03-10\n  - 2027-03-22\n  - 2027-04-14\n  - 2027-04-15',
      '\n  - 2027-04-19\n  - 2027-05-17\n  - 2027-06-16\n  - 2027-10-29')),
  version = version + 1
WHERE mic = 'XBOM' AND LOCATE('authoritativeThrough: 2026', rule_yaml) > 0
  AND LOCATE('\n  - 2026-12-25', rule_yaml) > 0 AND LOCATE('2027-', rule_yaml) = 0;

-- Singapore: Government Gazette No. 3467 of 2026-06-18. The fixed holidays and Good Friday come from the rules.
UPDATE trading_calendar_rule_set
SET rule_yaml = REPLACE(REPLACE(REPLACE(rule_yaml, 'authoritativeThrough: 2026', 'authoritativeThrough: 2027'),
    'exceptions are listed below as additionalClosures and openDates.',
    'exceptions are listed below as additionalClosures and openDates. 2027: Government Gazette No. 3467 of 2026-06-18.'),
    '\n  - 2026-11-09',
    '\n  - 2026-11-09\n  - 2027-02-08\n  - 2027-03-10\n  - 2027-05-17\n  - 2027-05-20\n  - 2027-10-28'),
  version = version + 1
WHERE mic = 'XSES' AND LOCATE('authoritativeThrough: 2026', rule_yaml) > 0
  AND LOCATE('\n  - 2026-11-09', rule_yaml) > 0 AND LOCATE('2027-', rule_yaml) = 0;

-- Jakarta: only the calculable holidays were delivered for 2026 and 2027. Calendars of the Indonesia Stock Exchange for
-- 2026 and for 2027 (Peng-00169/BEI.POP/09-2026 of 2026-09-16), including the collective leave days.
UPDATE trading_calendar_rule_set
SET rule_yaml = REPLACE(REPLACE(rule_yaml, 'exceptions are listed below as additionalClosures and openDates.',
    CONCAT('exceptions are listed below as additionalClosures and openDates. 2026 and 2027 follow the calendars of the\n',
      '  Indonesia Stock Exchange (2027: Peng-00169/BEI.POP/09-2026). From 2028 on only the calculable holidays are\n',
      '  contained, until the exchange announces its calendar.')),
    '\n  - 2026-02-17\n  - 2026-05-01\n  - 2026-05-14\n  - 2026-06-01\n  - 2027-05-06\n  - 2027-06-01',
    CONCAT('\n  - 2026-01-16\n  - 2026-02-16\n  - 2026-02-17\n  - 2026-03-18\n  - 2026-03-19\n  - 2026-03-20',
      '\n  - 2026-03-23\n  - 2026-03-24\n  - 2026-05-01\n  - 2026-05-14\n  - 2026-05-15\n  - 2026-05-27',
      '\n  - 2026-05-28\n  - 2026-06-01\n  - 2026-06-16\n  - 2026-08-25\n  - 2026-12-24\n  - 2027-01-05',
      '\n  - 2027-02-05\n  - 2027-03-08\n  - 2027-03-09\n  - 2027-03-10\n  - 2027-03-11\n  - 2027-03-12',
      '\n  - 2027-03-15\n  - 2027-03-25\n  - 2027-05-06\n  - 2027-05-17\n  - 2027-05-18\n  - 2027-05-19',
      '\n  - 2027-05-20\n  - 2027-06-01\n  - 2027-12-24')),
  version = version + 1
WHERE mic = 'XIDX' AND LOCATE(
  '\n  - 2026-02-17\n  - 2026-05-01\n  - 2026-05-14\n  - 2026-06-01\n  - 2027-05-06\n  - 2027-06-01', rule_yaml) > 0;

-- Korea: Constitution Day is a public holiday again since 2026, with a substitute day when it falls on a weekend.
UPDATE trading_calendar_rule_set
SET rule_yaml = REPLACE(rule_yaml, '  - {name: LiberationDay,',
    CONCAT('  - {name: ConstitutionDay, type: FIXED, month: 7, day: 17, observance: NEXT_MONDAY, validFrom: 2026}\n',
      '  - {name: LiberationDay,')),
  version = version + 1
WHERE mic = 'XKRX' AND LOCATE('  - {name: LiberationDay,', rule_yaml) > 0
  AND LOCATE('ConstitutionDay', rule_yaml) = 0 AND LOCATE('month: 7, day: 17', rule_yaml) = 0;

-- V0_40_2 filled 2026 and 2027, but 2028 was missing as well. Even one existing day preserves the administrator's
-- calendar for that year.
INSERT INTO trading_days_plus (trading_date)
SELECT candidates.trading_date
FROM (SELECT DATE('2028-01-01') + INTERVAL seq DAY AS trading_date FROM seq_0_to_365) AS candidates
WHERE WEEKDAY(candidates.trading_date) < 5
  AND DATE_FORMAT(candidates.trading_date, '%m-%d') NOT IN ('01-01', '12-25')
  AND NOT EXISTS (SELECT 1 FROM trading_days_plus existing
    WHERE existing.trading_date BETWEEN '2028-01-01' AND '2028-12-31');

-- id_task 53 = CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET; without an entity and without additional information it
-- rebuilds the calendars of all rule based exchanges and keeps the days entered by a user.
INSERT INTO task_data_change (id_task, execution_priority, entity, id_entity, earliest_start_time, creation_time,
  old_value_varchar, progress_state)
SELECT 53, 20, NULL, NULL, UTC_TIMESTAMP(), UTC_TIMESTAMP(), NULL, 0
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM task_data_change
  WHERE id_task = 53 AND id_entity IS NULL AND old_value_varchar IS NULL AND progress_state = 0);
-- SECTION-END trading_calendar_rules_2027
