#!/usr/bin/env bash
# Regression checks of util/shellscripts/gtcronrandom.sh on throw-away properties files. The
# time zone is UTC, so local and UTC minutes agree; uname and date are wrapped through PATH.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
script="$docker_dir/../util/shellscripts/gtcronrandom.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
REAL_DATE="$(command -v date)"
export PATH="$work/bin:$PATH" TZ=UTC REAL_DATE DATE_LOG="$work/date-calls" TEST_UNAME=Linux
unset GT_CRON_RANDOMIZE

cat > "$work/bin/uname" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$TEST_UNAME"
EOF
cat > "$work/bin/date" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$DATE_LOG"
exec "$REAL_DATE" "$@"
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2 2>/dev/null || true; exit 1; }
CHAIN='gt.eod.cron.quotation gt.dividend.update.data gt.standing.order.execution gt.check.inactive.dividend
  gt.hold.consistency.check gt.hold.daily.total.update'
OFFSETS='0 6 21 36 51 66'
WEEKLY=gt.fundamental.load.cron
SECTOR=gt.sector.load.cron

run() {
  local file="$1"
  shift
  : > "$DATE_LOG"
  bash "$script" --file "$file" "$@" > "$work/output" 2>&1 || fail "gtcronrandom.sh failed on $file"
}
# Value of the last active definition of KEY in FILE.
value_of() {
  sed -n "s/^[[:space:]]*${1//./\\.}[[:space:]]*=[[:space:]]*\\(.*\\)\$/\\1/p" "$2" | tail -n 1
}
minutes_of() {
  local -a f
  read -r -a f <<< "$1"
  echo $(( 10#${f[2]%%,*} * 60 + 10#${f[1]} ))
}
# The chain keeps its gaps, starts inside the anchor window (by default 05:00-06:53; LOW is its first
# minute of the day) and keeps the evening hour of the last job.
check_chain() {
  local file="$1" low="${2:-300}" anchor key offset value i=0
  local -a offsets
  read -r -a offsets <<< "$OFFSETS"
  anchor="$(minutes_of "$(value_of gt.eod.cron.quotation "$file")")"
  [ "$anchor" -ge "$low" ] && [ "$anchor" -le $((low + 113)) ] || fail "anchor $anchor outside $low-$((low + 113))"
  for key in $CHAIN; do
    value="$(value_of "$key" "$file")"
    [[ "$value" =~ ^0\ [0-9]{1,2}\ [0-9]{2}(,22)?\ \*\ \*\ \?$ ]] || fail "$key has the malformed value '$value'"
    offset=$(( $(minutes_of "$value") - anchor ))
    [ "$offset" = "${offsets[$i]}" ] || fail "$key is $offset minutes after the anchor, expected ${offsets[$i]}"
    i=$((i + 1))
  done
  [[ "$(value_of gt.hold.daily.total.update "$file")" == *,22\ * ]] || fail 'lost the evening run at 22'
  [[ "$(value_of "$WEEKLY" "$file")" =~ ^0\ [0-9]{1,2}\ [34]\ \*\ \*\ SAT$ ]] || fail 'weekly load outside 03:00-04:59'
  [[ "$(value_of "$SECTOR" "$file")" =~ ^0\ [0-9]{1,2}\ [34]\ \*\ \*\ SUN$ ]] || fail 'sector load outside 03:00-04:59'
}

# Active definitions (one indented), commented templates with # and ! and a missing key. A key
# that only begins with a chain key's name and a key with a space before '=' are present too.
cat > "$work/mixed.properties" <<'EOF'
# Grafioschtrader production properties
spring.datasource.url=jdbc:mariadb://localhost/grafioschtrader
gt.eod.cron.quotation=0 54 05 * * ?
gt.eod.cron.quotationExtra=keep me
   gt.dividend.update.data = 0 0 06 * * ?
#gt.standing.order.execution=0 15 06 * * ?
! gt.check.inactive.dividend=0 30 06 * * ?
# gt.check.inactive.dividend=second template stays
gt.hold.daily.total.update=0 0 07,22 * * ?
gt.fundamental.load.cron=0 23 4 * * SAT
EOF
run "$work/mixed.properties"
check_chain "$work/mixed.properties"
grep -q -- '-d' "$DATE_LOG" || fail 'Linux path did not use date -d'
mixed="$work/mixed.properties"
{
  printf '%s\n' '# Grafioschtrader production properties' 'spring.datasource.url=jdbc:mariadb://localhost/grafioschtrader'
  printf 'gt.eod.cron.quotation=%s\n' "$(value_of gt.eod.cron.quotation "$mixed")"
  printf '%s\n' 'gt.eod.cron.quotationExtra=keep me'
  printf '   gt.dividend.update.data=%s\n' "$(value_of gt.dividend.update.data "$mixed")"
  printf 'gt.standing.order.execution=%s\n' "$(value_of gt.standing.order.execution "$mixed")"
  printf 'gt.check.inactive.dividend=%s\n' "$(value_of gt.check.inactive.dividend "$mixed")"
  printf '%s\n' '# gt.check.inactive.dividend=second template stays'
  printf 'gt.hold.daily.total.update=%s\n' "$(value_of gt.hold.daily.total.update "$mixed")"
  printf 'gt.fundamental.load.cron=%s\n' "$(value_of "$WEEKLY" "$mixed")"
  printf '\n%s\n' '# Weekly data load, moved to a random minute by gtcronrandom.sh (UTC).'
  printf 'gt.sector.load.cron=%s\n' "$(value_of "$SECTOR" "$mixed")"
  printf '\n%s\n%s\n' '# Daily data-fetch schedule, spread over a random slot by gtcronrandom.sh.' \
    '# The times are UTC. Change a value here and the script leaves all of them alone.'
  printf 'gt.hold.consistency.check=%s\n' "$(value_of gt.hold.consistency.check "$mixed")"
} > "$work/expected"
cmp -s "$work/expected" "$mixed" || { diff "$work/expected" "$mixed" >&2 || true; fail 'unexpected rewrite of the mixed file'; }

# A second run changes nothing: the values differ from the shipped defaults now.
cp "$mixed" "$work/after-first"
run "$mixed"
cmp -s "$work/after-first" "$mixed" || fail 'second run changed the file'
grep -q 'was adjusted already' "$work/output" || fail 'missing the customized notice'

# An empty file receives the weekly loads and the whole chain, appended.
: > "$work/empty.properties"
run "$work/empty.properties"
check_chain "$work/empty.properties"
[ "$(grep -c '=' "$work/empty.properties")" = 8 ] || fail 'empty file did not receive eight keys'

# Commented templates only, written by the installers: each turns into an active line in place.
for key in $WEEKLY $SECTOR $CHAIN; do printf '# %s=template\n' "$key"; done > "$work/templates.properties"
run "$work/templates.properties"
check_chain "$work/templates.properties"
if grep -q '^#' "$work/templates.properties"; then fail 'a commented template remained'; fi
[ "$(wc -l < "$work/templates.properties" | tr -d ' ')" = 8 ] || fail 'templates were appended instead of replaced'

# On macOS date -d sets the kernel's daylight saving value: the Darwin path must not call it.
: > "$work/darwin.properties"
TEST_UNAME=Darwin run "$work/darwin.properties"
check_chain "$work/darwin.properties"
if grep -q -- '-d' "$DATE_LOG"; then fail "Darwin path called date -d: $(cat "$DATE_LOG")"; fi

# The desktop window starts at 09:00 local time; an invalid start changes nothing.
: > "$work/desktop.properties"
run "$work/desktop.properties" --window-start 09:00
check_chain "$work/desktop.properties" 540
cp "$work/empty.properties" "$work/before-invalid"
if bash "$script" --file "$work/empty.properties" --force --window-start 9:75 > "$work/output" 2>&1; then
  fail 'an invalid --window-start was accepted'
fi
cmp -s "$work/before-invalid" "$work/empty.properties" || fail 'an invalid --window-start changed the file'

# A draw that lands exactly on a shipped default must not be kept: the next run would take the
# value for an untouched one and draw again. The script draws the weekly minutes first
# (120 slots from 03:00 UTC, defaults 04:23 and 04:43) and the chain anchor third (114 slots from
# 05:00 local = UTC here, default 05:54). The seeds are searched with this bash, whose generator
# the script then uses.
find_seed() {
  bash -c 'for (( seed = 0; seed < 50000; seed++ )); do
      RANDOM=$seed
      for (( i = 0; i < $1; i++ )); do value=$RANDOM; done
      if (( value % $2 == $3 )); then echo "$seed"; exit 0; fi
    done
    exit 1' _ "$@" || fail "no seed found for draw $1"
}
for case in "1 120 83 $WEEKLY 0 23 4 * * SAT" "2 120 103 $SECTOR 0 43 4 * * SUN" \
  "3 114 54 gt.eod.cron.quotation 0 54 05 * * ?"; do
  read -r draw slots hit key default <<< "$case"
  seed="$(find_seed "$draw" "$slots" "$hit")"
  : > "$work/seeded.properties"
  bash -c 'RANDOM=$1; shift; . "$0" "$@"' "$script" "$seed" --file "$work/seeded.properties" \
    > "$work/output" 2>&1 || fail "seeded run $draw failed"
  [ "$(value_of "$key" "$work/seeded.properties")" != "$default" ] || fail "$key kept the drawn default $default"
  cp "$work/seeded.properties" "$work/after-seeded"
  run "$work/seeded.properties"
  cmp -s "$work/after-seeded" "$work/seeded.properties" || fail "a run after a drawn default ($key) changed the file"
done

printf 'PASS: active, commented and missing keys, idempotence, chain gaps, the window start, drawn defaults and the Darwin date path\n'
