#!/usr/bin/env bash
# Regression checks of backup.sh and of the backup sets gt_backup_set writes, in a throw-away
# installation folder. Docker is simulated through PATH; date is pinned to one second, so that two
# runs fall into the same second.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
host_os="$(uname -s)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin" "$work/inst/config"
REAL_DATE="$(command -v date)"
export PATH="$work/bin:$PATH" REAL_DATE TEST_LOG="$work/commands" TEST_DUMP=ok

cat > "$work/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf 'docker %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'compose version'|'compose up -d mariadb') ;;
  'compose ps -q mariadb') echo db-id ;;
  'compose ps -a -q backend') echo backend-id ;;
  'inspect -f {{.State.Health.Status}} db-id') echo healthy ;;
  'inspect -f {{.Config.Image}} backend-id') echo ghcr.io/grafioschtrader/grafioschtrader-backend:0.9.0 ;;
  'compose exec -T mariadb mariadb-dump '*)
    [ "$TEST_DUMP" = ok ] || { printf 'mariadb-dump: Got error 2002\n' >&2; exit 2; }
    printf 'CREATE TABLE `t` (`id` int);\nINSERT INTO `t` VALUES (1);\n' ;;
  'compose exec -T mariadb mariadb -uroot '*) echo 0.9.0 ;;
  *) printf 'Unexpected Docker command: %s\n' "$*" >&2; exit 99 ;;
esac
EOF
cat > "$work/bin/date" <<'EOF'
#!/usr/bin/env bash
if [ "$*" = '+%Y-%m-%d-%H%M%S' ]; then echo 2026-12-06-142233; else exec "$REAL_DATE" "$@"; fi
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2 2>/dev/null || true; exit 1; }
inst="$work/inst"
cp "$docker_dir/backup.sh" "$docker_dir/gt-portable.sh" "$inst/"
printf 'DB_ROOT_PASSWORD=test-root\nGT_VERSION=0.9.0\n' > "$inst/.env"
printf 'gt.eod.cron.quotation=0 41 10 * * ?\n' > "$inst/config/application-production.properties"
run_backup() { bash "$inst/backup.sh" "$@" > "$work/output" 2>&1; }
manual_sets() { (cd "$inst/backups" && LC_COLLATE=C; for s in manual-*; do if [ -d "$s" ]; then echo "$s"; fi; done); }

# Two runs in the same second give two complete sets.
run_backup || fail 'first backup failed'
run_backup || fail 'second backup failed'
[ "$(manual_sets | tr '\n' ' ')" = 'manual-2026-12-06-142233 manual-2026-12-06-142233-2 ' ] \
  || fail "unexpected sets: $(manual_sets | tr '\n' ' ')"
set_dir="$inst/backups/manual-2026-12-06-142233"
for part in database.sql.gz env VERSION config/application-production.properties; do
  [ -f "$set_dir/$part" ] || fail "the set lacks $part"
done
cmp -s "$inst/.env" "$set_dir/env" || fail 'env is not a copy of .env'
[ "$(env_get image "$set_dir/VERSION")" = 0.9.0 ] || fail 'VERSION lacks the image tag'
[ "$(env_get schema "$set_dir/VERSION")" = 0.9.0 ] || fail 'VERSION lacks the schema version'
gzip -dc "$set_dir/database.sql.gz" | grep '^INSERT INTO `t`' >/dev/null || fail 'the dump is not in the set'
grep -q 'Backup written to ' "$work/output" || fail 'missing the closing line with the path'
case "$host_os" in
  MINGW*|MSYS*|CYGWIN*) ;;   # the folder inherits the ACL of the user profile there
  *) [ "$(ls -ld "$set_dir" | cut -c1-10)" = drwx------ ] || fail "the set is readable by others: $(ls -ld "$set_dir")" ;;
esac

# --keep 1 removes the older manual sets with their env copies, never a pre-* set.
mkdir -p "$inst/backups/pre-0.9.0-2026-01-01-000000"
printf 'x' > "$inst/backups/pre-0.9.0-2026-01-01-000000/env"
run_backup --keep 1 || fail 'backup with --keep 1 failed'
[ "$(manual_sets | tr '\n' ' ')" = 'manual-2026-12-06-142233-3 ' ] || fail "--keep 1 left: $(manual_sets | tr '\n' ' ')"
[ -f "$inst/backups/pre-0.9.0-2026-01-01-000000/env" ] || fail '--keep removed a pre-* set'
if run_backup --keep 0; then fail '--keep 0 was accepted'; fi

# A failing dump leaves only an .incomplete-* directory and removes no set; one older than a day
# is cleared by the next run.
mkdir "$inst/backups/.incomplete-stale"
touch -t 202001010000 "$inst/backups/.incomplete-stale"
TEST_DUMP=fail run_backup --keep 1 && fail 'a failing dump was reported as success'
[ ! -e "$inst/backups/.incomplete-stale" ] || fail 'the stale incomplete directory was kept'
ls -d "$inst"/backups/.incomplete-* >/dev/null 2>&1 || fail 'no .incomplete-* directory after the failure'
[ "$(manual_sets | tr '\n' ' ')" = 'manual-2026-12-06-142233-3 ' ] || fail 'a failed backup changed the sets'

printf 'PASS: sets in the same second, contents, access, --keep and failed dumps\n'
