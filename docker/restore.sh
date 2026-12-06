#!/usr/bin/env bash
#
# Load a backup set written by backup.sh or update.sh into this installation.
#
#   bash restore.sh backups/manual-2026-12-06-142233
#
# The whole database of this installation is replaced by the one in the set. The set must come
# from the same release this installation runs. Before anything changes, the current state is
# kept as a backup set backups/pre-restore-*. Asks before it takes over the encryption password,
# the login signing key or config/ of the set. Works on Linux hosts and on Docker Desktop.
#
set -euo pipefail
cd "$(dirname "$0")"
[ -f gt-portable.sh ] || { printf 'ERROR: gt-portable.sh is missing next to restore.sh.\n' >&2; exit 1; }
# shellcheck source=gt-portable.sh
. ./gt-portable.sh

bold()  { printf '\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
warn()  { printf '\033[33m  ! %s\033[0m\n' "$*"; }
fail()  { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

# Asks a yes/no question; the answer must be given, the input running out counts as no.
ask_yes() {
  local answer=""
  read -r -p "$1 [y/N] " answer || return 1
  case "$answer" in [yY]*) return 0 ;; *) return 1 ;; esac
}

SET=""
for arg in "$@"; do
  case "$arg" in
    -h|--help) sed -n '3,10p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) fail "unknown option: $arg. See --help." ;;
    *) [ -z "$SET" ] || fail "name exactly one backup set."; SET="${arg%/}" ;;
  esac
done
# Without an argument, as from the Restore launcher, the sets under backups/ are offered, newest first.
choose_set() {
  local -a sets=()
  local set choice i
  # shellcheck disable=SC2012  # the names are written by gt_backup_set and carry no newlines
  while IFS= read -r set; do
    set="${set%/}"
    if [ -f "$set/VERSION" ]; then sets+=("$set"); fi
  done < <(ls -1dt backups/*/ 2>/dev/null || true)
  [ "${#sets[@]}" -gt 0 ] || fail "no backup set was found under $(display_path .)/backups.
       Copy the set folder there, or name it: bash restore.sh <set folder>"
  bold "Backup sets, newest first:"
  i=1
  for set in "${sets[@]}"; do
    info "$i) ${set#backups/}  (release $(env_get image "$set/VERSION"))"
    i=$((i + 1))
  done
  read -r -p "Number of the set to load: " choice || fail "no set was chosen — nothing was changed."
  [[ "$choice" =~ ^[0-9]+$ ]] && [ "$choice" -ge 1 ] && [ "$choice" -le "${#sets[@]}" ] \
    || fail "no set with the number '$choice' — nothing was changed."
  SET="${sets[$((choice - 1))]}"
}
if [ -z "$SET" ]; then
  [ -t 0 ] || fail "name the backup set to load, e.g.: bash restore.sh backups/manual-2026-12-06-142233"
  choose_set
fi

command -v docker >/dev/null 2>&1 || fail "docker is not installed."
docker compose version >/dev/null 2>&1 || fail "the 'docker compose' plugin is missing."
[ -f .env ] || fail "no .env found next to restore.sh. Install Grafioschtrader first, then load the set."
if is_desktop; then desktop_engine_check; fi

# --------------------------------------------------------------------------
# 1. The set is complete
# --------------------------------------------------------------------------
[ -d "$SET" ] || fail "$SET is not a directory."
for part in database.sql.gz env VERSION; do
  [ -f "$SET/$part" ] || fail "$SET is incomplete: $part is missing."
done
[ -d "$SET/config" ] || fail "$SET is incomplete: config/ is missing."
gzip -t "$SET/database.sql.gz" 2>/dev/null || fail "$SET/database.sql.gz is damaged."

# --------------------------------------------------------------------------
# 2. Same release
# --------------------------------------------------------------------------
# An older dump in a newer schema leaves the newer tables behind, and a newer dump cannot run on
# older code, so the set must come from the release this installation runs.
DB_NAME="$(env_get DB_NAME)"; DB_NAME="${DB_NAME:-grafioschtrader}"
DB_USER="$(env_get DB_USER)"; DB_USER="${DB_USER:-grafioschtrader}"
DB_ROOT_PASSWORD="$(env_get DB_ROOT_PASSWORD)"
[ -n "$DB_ROOT_PASSWORD" ] || fail "DB_ROOT_PASSWORD is missing from .env."
docker compose up -d mariadb >/dev/null || fail "could not start the database container."
wait_healthy mariadb 150 || fail "the database did not become healthy. Check 'docker compose logs mariadb'."
set_image="$(env_get image "$SET/VERSION")"
set_schema="$(env_get schema "$SET/VERSION")"
current_image="$(backend_image_tag)"
current_schema="$(schema_version)"
mismatch=false
case "$set_image:$current_image" in
  *latest*|*unknown*|:*|*:) ;;
  *) [ "$set_image" = "$current_image" ] || mismatch=true ;;
esac
if [ -n "$set_schema" ] && [ -n "$current_schema" ] && [ "$set_schema" != "$current_schema" ]; then
  mismatch=true
fi
if $mismatch; then
  fail "the set comes from release ${set_image:-?} (database ${set_schema:-?}), this installation runs
       ${current_image:-?} (database ${current_schema:-?}). Bring this installation to the release of the set
       first (bash update.sh ${set_image:-<version>}), then run restore.sh again."
fi

# --------------------------------------------------------------------------
# 3. Questions, before anything changes
# --------------------------------------------------------------------------
bold "Loading $SET (release ${set_image:-?}, database ${set_schema:-?})"
warn "The whole database of this installation is replaced by the one in the set."
ask_yes "Continue?" || fail "cancelled — nothing was changed."

take_keys=()
for key in JASYPT_ENCRYPTOR_PASSWORD JWT_SECRET; do
  [ "$(env_get "$key" "$SET/env")" = "$(env_get "$key")" ] && continue
  case "$key" in
    JASYPT_ENCRYPTOR_PASSWORD)
      info "The set uses another JASYPT_ENCRYPTOR_PASSWORD. The API keys of the data providers and the"
      info "authenticator secrets in its database are encrypted with it and stay unreadable without it." ;;
    JWT_SECRET)
      info "The set uses another JWT_SECRET. Keeping the current one only signs everybody out." ;;
  esac
  if ask_yes "Take over $key from the set?"; then take_keys+=("$key"); fi
done

take_config=false
if ! diff -r -q config "$SET/config" >/dev/null 2>&1; then
  info "config/ of the set differs from the current one (schedule, application-production.properties,"
  info "own Java truststore)."
  if ask_yes "Replace config/ with the one of the set?"; then take_config=true; fi
fi

# --------------------------------------------------------------------------
# 4. Keep the current state, then take over .env values and config/
# --------------------------------------------------------------------------
bold "Keeping the current state"
gt_backup_set pre-restore
for key in ${take_keys[@]+"${take_keys[@]}"}; do
  env_set "$key" "$(env_get "$key" "$SET/env")"
  info "$key taken over from the set."
done
if $take_config; then
  rm -rf config.restore-new
  cp -Rp "$SET/config" config.restore-new
  rm -rf config
  mv config.restore-new config
  info "config/ taken over from the set."
fi

# --------------------------------------------------------------------------
# 5. Replace the database
# --------------------------------------------------------------------------
bold "Replacing the database"
docker compose stop backend web >/dev/null 2>&1 || true
# The definer account grafioschtrader@localhost exists because mariadb-init/10-gt-definer.sh created
# it when the volume was initialized; the dump creates triggers and procedures owned by it.
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" <<SQL \
  || fail "could not recreate the database. The previous state is in $GT_BACKUP_SET."
DROP DATABASE IF EXISTS \`$DB_NAME\`;
CREATE DATABASE \`$DB_NAME\`;
GRANT ALL PRIVILEGES ON \`$DB_NAME\`.* TO '$DB_USER'@'%';
GRANT ALL PRIVILEGES ON \`$DB_NAME\`.* TO 'grafioschtrader'@'localhost';
SQL
gzip -dc "$SET/database.sql.gz" \
  | docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" --default-character-set=utf8mb4 "$DB_NAME" \
  || fail "loading the dump failed. The previous state is in $GT_BACKUP_SET (bash restore.sh $GT_BACKUP_SET)."
# MDEV-28327: rebuild the InnoDB statistics after a bulk load.
docker compose exec -T mariadb mariadb-check -uroot -p"$DB_ROOT_PASSWORD" -a "$DB_NAME" < /dev/null >/dev/null \
  || warn "mariadb-check -a reported a problem; the data was loaded."
if is_desktop; then apply_public_base_url >/dev/null || warn "g.public.base.url could not be updated."; fi

# --------------------------------------------------------------------------
# 6. Start
# --------------------------------------------------------------------------
bold "Starting Grafioschtrader"
docker compose up -d --wait --wait-timeout 1800 \
  || fail "Grafioschtrader did not become ready. Check 'docker compose logs backend'."
echo
bold "The backup set was loaded."
info "Log in with the accounts of the set. The state before the restore is in $GT_BACKUP_SET."
