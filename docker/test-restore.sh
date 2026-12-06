#!/usr/bin/env bash
# Regression checks of restore.sh in a throw-away installation folder with a hand-made backup set.
# Docker is simulated through PATH; the SQL that reaches the simulated database is recorded.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
export PATH="$work/bin:$PATH" TEST_LOG="$work/commands" TEST_SQL="$work/sql" TEST_IMAGE=0.9.0 TEST_SCHEMA=0.9.0

cat > "$work/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf 'docker %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'compose version'|'compose up -d mariadb'|'compose stop backend web') ;;
  'compose up -d --wait --wait-timeout 1800') ;;
  'compose ps -q mariadb') echo db-id ;;
  'compose ps -a -q backend') echo backend-id ;;
  'inspect -f {{.State.Health.Status}} db-id') echo healthy ;;
  'inspect -f {{.Config.Image}} backend-id') echo "ghcr.io/grafioschtrader/grafioschtrader-backend:$TEST_IMAGE" ;;
  # Like the real 'docker compose exec -T', every exec reads the standard input it is given; a call
  # that does not redirect it swallows the answers restore.sh still has to read.
  'compose exec -T mariadb mariadb-dump '*) cat > /dev/null; printf 'CREATE TABLE `current` (`id` int);\n' ;;
  'compose exec -T mariadb mariadb-check '*) cat > /dev/null ;;
  *'select version from flyway_schema_history'*) cat > /dev/null; echo "$TEST_SCHEMA" ;;
  'compose exec -T mariadb mariadb -uroot '*) cat >> "$TEST_SQL" ;;
  *) printf 'Unexpected Docker command: %s\n' "$*" >&2; exit 99 ;;
esac
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2 2>/dev/null || true; exit 1; }

# An installation with its own secrets and config/, and a set from the same release with others.
new_installation() {
  inst="$work/inst"
  rm -rf "$inst"
  mkdir -p "$inst/config" "$inst/backups/manual-2026-12-06-142233/config"
  cp "$docker_dir/restore.sh" "$docker_dir/gt-portable.sh" "$inst/"
  printf 'DB_ROOT_PASSWORD=current-root\nDB_PASSWORD=current-db\nJWT_SECRET=same-jwt\nJASYPT_ENCRYPTOR_PASSWORD=current-jasypt\n' \
    > "$inst/.env"
  printf 'gt.eod.cron.quotation=0 54 05 * * ?\n' > "$inst/config/application-production.properties"
  set_dir="$inst/backups/manual-2026-12-06-142233"
  printf 'CREATE TABLE `restored` (`id` int);\nINSERT INTO `restored` VALUES (42);\n' | gzip > "$set_dir/database.sql.gz"
  printf 'DB_ROOT_PASSWORD=old-root\nDB_PASSWORD=old-db\nJWT_SECRET=same-jwt\nJASYPT_ENCRYPTOR_PASSWORD=old-jasypt\n' \
    > "$set_dir/env"
  printf 'gt.eod.cron.quotation=0 41 10 * * ?\n' > "$set_dir/config/application-production.properties"
  printf 'image=0.9.0\nschema=0.9.0\n' > "$set_dir/VERSION"
  : > "$TEST_LOG"; : > "$TEST_SQL"
}
run_restore() {
  local answers="$1"
  shift
  printf '%b' "$answers" | bash "$inst/restore.sh" "$@" > "$work/output" 2>&1
}
expect_output() { grep -qF -- "$1" "$work/output" || fail "missing output '$1'"; }
expect_untouched() {
  if grep -q 'DROP DATABASE' "$TEST_SQL"; then fail 'the database was replaced'; fi
  if grep -q 'compose stop backend web' "$TEST_LOG"; then fail 'the application was stopped'; fi
  [ "$(env_get JASYPT_ENCRYPTOR_PASSWORD "$inst/.env")" = current-jasypt ] || fail '.env was changed'
}

# Another release: stop and name the update, nothing changes.
new_installation
if TEST_IMAGE=0.9.1 TEST_SCHEMA=0.9.1 run_restore 'y\ny\ny\n' backups/manual-2026-12-06-142233; then
  fail 'a set of another release was loaded'
fi
expect_output 'bash update.sh 0.9.0'
expect_untouched

# An incomplete set stops.
new_installation
rm "$set_dir/VERSION"
if run_restore 'y\n' "$set_dir"; then fail 'an incomplete set was loaded'; fi
expect_output 'VERSION is missing'
expect_untouched

# Declining the first question changes nothing.
new_installation
if run_restore 'n\n' "$set_dir"; then fail 'declining did not stop the restore'; fi
expect_untouched

# The full path: the differing JASYPT password is asked for and taken over, the equal JWT secret is
# not asked for, config/ is replaced, and the database is recreated, loaded and checked.
new_installation
run_restore 'y\ny\ny\n' backups/manual-2026-12-06-142233/ || fail 'the restore failed'
expect_output 'The set uses another JASYPT_ENCRYPTOR_PASSWORD'
if grep -q 'another JWT_SECRET' "$work/output"; then fail 'asked for the unchanged JWT_SECRET'; fi
[ "$(env_get JASYPT_ENCRYPTOR_PASSWORD "$inst/.env")" = old-jasypt ] || fail 'JASYPT_ENCRYPTOR_PASSWORD not taken over'
[ "$(env_get DB_PASSWORD "$inst/.env")" = current-db ] || fail 'the database password of the volume was replaced'
grep -q '0 41 10' "$inst/config/application-production.properties" || fail 'config/ was not taken over'
ls -d "$inst"/backups/pre-restore-* >/dev/null 2>&1 || fail 'no pre-restore set was written'
pre="$(ls -d "$inst"/backups/pre-restore-* | head -n 1)"
[ "$(env_get JASYPT_ENCRYPTOR_PASSWORD "$pre/env")" = current-jasypt ] || fail 'the pre-restore set holds the new .env'
grep -q '0 54 05' "$pre/config/application-production.properties" || fail 'the pre-restore set holds the new config/'
for sql in 'DROP DATABASE IF EXISTS `grafioschtrader`;' 'CREATE DATABASE `grafioschtrader`;' \
    "GRANT ALL PRIVILEGES ON \`grafioschtrader\`.* TO 'grafioschtrader'@'%';" \
    "GRANT ALL PRIVILEGES ON \`grafioschtrader\`.* TO 'grafioschtrader'@'localhost';" \
    'INSERT INTO `restored` VALUES (42);'; do
  grep -qF -- "$sql" "$TEST_SQL" || fail "the database did not receive: $sql"
done
[ "$(grep -n 'DROP DATABASE' "$TEST_SQL" | cut -d: -f1)" -lt "$(grep -n 'INSERT INTO `restored`' "$TEST_SQL" | cut -d: -f1)" ] \
  || fail 'the dump was loaded before the database was recreated'
grep -q 'docker compose exec -T mariadb mariadb-check -uroot -pcurrent-root -a grafioschtrader' "$TEST_LOG" \
  || fail 'mariadb-check -a was not run'
grep -q 'docker compose up -d --wait --wait-timeout 1800' "$TEST_LOG" || fail 'the stack was not started again'

# Keeping the current secrets and config/ is possible.
new_installation
run_restore 'y\nn\nn\n' "$set_dir" || fail 'the restore without takeovers failed'
[ "$(env_get JASYPT_ENCRYPTOR_PASSWORD "$inst/.env")" = current-jasypt ] || fail 'JASYPT taken over against the answer'
grep -q '0 54 05' "$inst/config/application-production.properties" || fail 'config/ replaced against the answer'

printf 'PASS: release check, incomplete set, declining, takeover questions, SQL sequence and restart\n'
