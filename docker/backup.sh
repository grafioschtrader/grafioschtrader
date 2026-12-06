#!/usr/bin/env bash
#
# Back up this Grafioschtrader installation into a backup set under backups/.
#
#   bash backup.sh             write a set backups/manual-YYYY-MM-DD-HHMMSS
#   bash backup.sh --keep N    then keep only the newest N manual sets (default 10)
#
# A set holds the verified database dump, a copy of .env, config/ and VERSION (image tag of
# the backend and the highest database migration). restore.sh loads it again. Sets written by
# update.sh before an update (pre-*) are never deleted here. Copy the sets to another device:
# they survive a reset of Docker, but not the loss of this computer.
#
set -euo pipefail
cd "$(dirname "$0")"
[ -f gt-portable.sh ] || { printf 'ERROR: gt-portable.sh is missing next to backup.sh.\n' >&2; exit 1; }
# shellcheck source=gt-portable.sh
. ./gt-portable.sh

bold()  { printf '\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
warn()  { printf '\033[33m  ! %s\033[0m\n' "$*"; }
fail()  { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

KEEP=10
while [ $# -gt 0 ]; do
  case "$1" in
    --keep)
      [[ "${2:-}" =~ ^[0-9]+$ ]] && [ "$((10#$2))" -ge 1 ] || fail "--keep expects a number of at least 1."
      KEEP=$((10#$2)); shift 2 ;;
    -h|--help) sed -n '3,11p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    *) fail "unknown argument: $1. See --help." ;;
  esac
done

command -v docker >/dev/null 2>&1 || fail "docker is not installed."
docker compose version >/dev/null 2>&1 || fail "the 'docker compose' plugin is missing."
[ -f .env ] || fail "no .env found next to backup.sh. Run install.sh first."
if is_desktop; then desktop_engine_check; fi

bold "Backing up Grafioschtrader"
gt_backup_set manual

# Only after the new set is complete, so a failed backup never removes a good one. The names carry
# the time, so their order is the order of creation.
LC_COLLATE=C
sets=()
for set in backups/manual-*; do
  if [ -d "$set" ]; then sets+=("$set"); fi
done
i=0
while [ "$i" -lt $(( ${#sets[@]} - KEEP )) ]; do
  rm -rf "${sets[$i]}"
  info "Removed the older set ${sets[$i]}"
  i=$((i + 1))
done

echo
bold "Backup written to $(display_path "$GT_BACKUP_SET")"
info "Copy this folder to another device (USB stick, network drive, cloud storage): it contains"
info "the passwords of the installation, and it survives a reset of Docker but not the loss of"
info "this computer. Load it again with: bash restore.sh $GT_BACKUP_SET"
