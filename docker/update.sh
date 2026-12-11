#!/usr/bin/env bash
#
# Update a Docker-based Grafioschtrader installation.
#
#   ./update.sh              update to the version currently set in .env
#   ./update.sh 0.40.7.1   switch to an exact version
#   ./update.sh latest       track the newest release
#   ./update.sh --build      build the images from source instead of pulling
#   ./update.sh --replace-modified   also replace deployment files edited here
#   ./update.sh --skip-files         leave the deployment files as they are
#
# The script first brings the deployment files (docker-compose.yml, this script,
# the helpers) to the target release, then writes a backup set (database, .env,
# config/) under backups/, migrates renamed configuration keys if the release
# needs it, obtains the new images — by pulling the published ones, or by
# building them from source if pulling is not possible — and finally waits until
# the backend has finished its database migrations. Safe to re-run; nothing is
# deleted. On Docker Desktop the target is always pinned to a release number.
#
set -euo pipefail
cd "$(dirname "$0")"
ORIG_ARGS=("$@")
[ -f gt-portable.sh ] || {
  printf 'ERROR: gt-portable.sh is missing next to update.sh. Fetch both from the release tag:\n' >&2
  printf '       git -C .. checkout V<version> -- docker/update.sh docker/gt-portable.sh\n' >&2
  exit 1
}
# shellcheck source=gt-portable.sh
. ./gt-portable.sh

bold()  { printf '\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
warn()  { printf '\033[33m  ! %s\033[0m\n' "$*"; }
fail()  { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

# --------------------------------------------------------------------------
# 1. Arguments
# --------------------------------------------------------------------------
FORCE_BUILD=false
REPLACE_MODIFIED=false
SKIP_FILES=false
TARGET=""
for arg in "$@"; do
  case "$arg" in
    --build) FORCE_BUILD=true ;;
    --replace-modified) REPLACE_MODIFIED=true ;;
    --skip-files) SKIP_FILES=true ;;
    -h|--help) sed -n '3,17p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) fail "unknown option: $arg" ;;
    *) TARGET="$arg" ;;
  esac
done

command -v docker >/dev/null 2>&1 \
  || fail "docker is not installed. See https://docs.docker.com/engine/install/"
docker compose version >/dev/null 2>&1 \
  || fail "the 'docker compose' plugin is missing."
[ -f .env ] || fail "no .env found. Run install.sh first."

warn_env_duplicates
DB_ROOT_PASSWORD="$(env_get DB_ROOT_PASSWORD)"
DB_NAME="$(env_get DB_NAME)"
DB_NAME="${DB_NAME:-grafioschtrader}"
[ -n "$DB_ROOT_PASSWORD" ] || fail "DB_ROOT_PASSWORD is missing from .env."
DESKTOP=false
if is_desktop; then
  DESKTOP=true
  desktop_engine_check
  $FORCE_BUILD && fail "--build is not available on Docker Desktop: the installation holds no source code."
fi

# --------------------------------------------------------------------------
# 1b. Deployment files
# --------------------------------------------------------------------------
# An image update alone never reaches the files on this host: docker-compose.yml,
# this script, the other scripts here and the two helpers in ../util/shellscripts
# would otherwise stay at whatever the original checkout brought, so a changed
# container variable or health check never arrives (issue #240). They are brought
# to the target release here, before anything else changes. A file is replaced
# only while it is still the one a release delivered; a file edited on this host
# stops the update instead, unless --replace-modified is given. .env, config/ and
# the Docker volumes are never touched. .gt-deployment.sha256 records what was
# delivered, so the next update can tell a delivered file from an edited one.
# When this script itself changes, the new one takes over and starts over.
GT_REPO_URL=https://github.com/grafioschtrader/grafioschtrader.git
GT_REPO_ARCHIVE=https://github.com/grafioschtrader/grafioschtrader/archive/refs/tags
GT_RELEASE_API=https://api.github.com/repos/grafioschtrader/grafioschtrader/releases/latest
GT_COMPARE_API=https://api.github.com/repos/grafioschtrader/grafioschtrader/compare
DEPLOYMENT_MANIFEST=.gt-deployment.sha256
DOCKER_DIR="$(basename "$PWD")"

# True when the parent directory is the top of a git checkout (the installation
# was made with git clone, as the README describes).
IS_GIT=false
if command -v git >/dev/null 2>&1 \
    && [ "$(git -C .. rev-parse --is-inside-work-tree 2>/dev/null || true)" = true ] \
    && [ -z "$(git -C .. rev-parse --show-prefix 2>/dev/null)" ]; then
  IS_GIT=true
fi

# Release path (docker/..., util/...) -> path seen from this directory / from the parent.
host_path()   { case "$1" in docker/*) printf '%s\n' "${1#docker/}" ;; *) printf '../%s\n' "$1" ;; esac; }
parent_path() { case "$1" in docker/*) printf '%s\n' "$DOCKER_DIR/${1#docker/}" ;; *) printf '%s\n' "$1" ;; esac; }

# "latest" is resolved to the newest published release, the one the latest image tag points to.
# A rate-limited or HTML answer of api.github.com yields no tag, and the tags of the repository
# decide instead.
resolve_release() {
  local tag=""
  if [ "$1" != latest ]; then printf '%s\n' "$1"; return; fi
  if command -v curl >/dev/null 2>&1; then
    tag="$(curl -fsSL "$GT_RELEASE_API" 2>/dev/null \
      | sed -n 's/.*"tag_name": *"V\([0-9][0-9.]*\)".*/\1/p' | head -n 1)" || tag=""
  fi
  if [ -z "$tag" ] && command -v git >/dev/null 2>&1; then
    tag="$(git ls-remote --tags --refs "$GT_REPO_URL" 2>/dev/null \
      | sed -n 's#.*refs/tags/V\([0-9][0-9.]*\)$#\1#p' | version_sort | tail -n 1)" || tag=""
  fi
  printf '%s\n' "$tag"
}

# A desktop installation runs only published images of a release that supports Docker Desktop. Both
# are checked before any file changes, so a release whose images are still being built leaves the
# running stack alone.
check_desktop_release() {
  local release="$1" image
  for image in grafioschtrader-backend grafioschtrader-web; do
    docker manifest inspect "ghcr.io/grafioschtrader/$image:$release" >/dev/null 2>&1 \
      || fail "the images of V$release are not published yet — nothing was changed and Grafioschtrader
       keeps running. Run the update again in about 30 minutes."
  done
}

# Extracts docker/ and the two helpers of release V<version> into a directory.
fetch_release() {
  local tag="V$1" dir="$2"
  local -a depth=()
  mkdir -p "$dir"
  if $IS_GIT; then
    if ! git -C .. rev-parse -q --verify "refs/tags/$tag^{commit}" >/dev/null; then
      # Deepening is fine, but a complete clone must not be turned into a shallow one.
      if [ "$(git -C .. rev-parse --is-shallow-repository)" = true ]; then depth=(--depth 1); fi
      with_timeout 120 git -C .. fetch -q ${depth[@]+"${depth[@]}"} origin "refs/tags/$tag:refs/tags/$tag" 2>/dev/null \
        || with_timeout 120 git -C .. fetch -q ${depth[@]+"${depth[@]}"} "$GT_REPO_URL" \
             "refs/tags/$tag:refs/tags/$tag" 2>/dev/null \
        || return 1
    fi
    git -C .. archive "$tag" docker util/shellscripts/gt_to_g_rename.sh util/shellscripts/gtcronrandom.sh \
      | tar -x -C "$dir" || return 1
  else
    command -v curl >/dev/null 2>&1 || return 1
    curl -fsSL "$GT_REPO_ARCHIVE/$tag.tar.gz" \
      | tar_extract_members - "$dir" '*/docker/*' \
          '*/util/shellscripts/gt_to_g_rename.sh' '*/util/shellscripts/gtcronrandom.sh' || return 1
  fi
  [ -f "$dir/docker/docker-compose.yml" ]
}

# Hash of the file as a release delivered it to this host, or nothing if unknown:
# the record of the last update, else the git index of the checkout, else the
# files of the release named in .env before this update.
baseline_hash() {
  if [ -f "$DEPLOYMENT_MANIFEST" ]; then
    awk -v p="$1" '$2 == p { print $1; exit }' "$DEPLOYMENT_MANIFEST"
  elif $IS_GIT && git -C .. cat-file -e ":$1" 2>/dev/null; then
    git -C .. show ":$1" | stream_sha256
  elif [ -n "$OLD_BUNDLE" ] && [ -f "$OLD_BUNDLE/$1" ]; then
    file_sha256 "$OLD_BUNDLE/$1"
  fi
}

# True while a file is exactly what the git checkout holds — delivered by git,
# not edited here — even after an earlier update recorded other hashes.
is_checkout_version() {
  $IS_GIT && git -C .. cat-file -e ":$1" 2>/dev/null \
    && [ "$(git -C .. show ":$1" | stream_sha256)" = "$2" ]
}

# Where the checked-out commit stands relative to release V<version>: identical,
# ahead, behind or diverged; nothing when it cannot be determined. A shallow
# clone (the README's git clone --depth 1) lacks the history, so GitHub compares
# the two commits; a commit GitHub does not know stays undetermined.
checkout_position() {
  local tag="V$1" head base
  head="$(git -C .. rev-parse HEAD)"
  base="$(git -C .. rev-parse -q --verify "refs/tags/$tag^{commit}" || true)"
  if [ -n "$base" ] && [ "$base" = "$head" ]; then
    echo identical
  elif [ -n "$base" ] && [ "$(git -C .. rev-parse --is-shallow-repository)" != true ]; then
    if git -C .. merge-base --is-ancestor "$base" "$head"; then echo ahead
    elif git -C .. merge-base --is-ancestor "$head" "$base"; then echo behind
    else echo diverged; fi
  elif command -v curl >/dev/null 2>&1; then
    curl -fsSL "$GT_COMPARE_API/$tag...$head?per_page=1" 2>/dev/null \
      | grep -oE '"status": *"(identical|ahead|behind|diverged)"' \
      | sed -n '1s/.*"\([a-z]*\)"$/\1/p' || true
  fi
}

refresh_deployment_files() {
  local release="$1" previous="$2" work rel host base current delivered position
  local -a changes=() conflicts=() existing=() manifest=()
  work="$(mktemp -d)"
  bold ""
  bold "Deployment files of release V$release"
  if ! fetch_release "$release" "$work/new"; then
    rm -rf "$work"
    fail "the deployment files of release V$release could not be fetched — nothing was changed.
       Check the network access to github.com, or run again with --skip-files to update the images alone."
  fi
  if $DESKTOP && [ ! -f "$work/new/docker/docker-compose.desktop.yml" ]; then
    rm -rf "$work"
    fail "release V$release does not support Docker Desktop — nothing was changed."
  fi

  # A checkout newer than the release (install.sh run from master) already has
  # newer deployment files. Replacing them with the release's would silently undo
  # fixes, e.g. bring back a DuckDNS updater that sends IPv4 against the choice in .env.
  if $IS_GIT; then
    position="$(checkout_position "$release")"
    case "$position" in
      identical|behind) ;;
      ahead|diverged)
        rm -rf "$work"
        warn "This checkout ($(git -C .. rev-parse --short HEAD)) is newer than release V$release ($position)."
        warn "Its deployment files are kept; the release would replace them with older ones."
        info "They follow the checkout: update it with git (e.g. git -C .. pull --ff-only)."
        return 0 ;;
      *)
        rm -rf "$work"
        fail "cannot tell whether this checkout ($(git -C .. rev-parse --short HEAD)) is newer than
       release V$release — nothing was changed. Replacing newer deployment files with older ones
       could undo fixes. Check the network access to api.github.com, or run again with --skip-files
       to keep the files and update the images alone." ;;
    esac
  fi
  OLD_BUNDLE=""
  if [ ! -f "$DEPLOYMENT_MANIFEST" ] && ! $IS_GIT && [ -n "$previous" ] && [ "$previous" != latest ] \
      && [ "$previous" != "$release" ] && fetch_release "$previous" "$work/old"; then
    OLD_BUNDLE="$work/old"
  fi

  while IFS= read -r rel; do
    case "$rel" in docker/config/*|docker/.env) continue ;; esac
    # The helpers are only kept up to date where the installation has them.
    case "$rel" in util/*) [ -d ../util/shellscripts ] || continue ;; esac
    host="$(host_path "$rel")"
    delivered="$(file_sha256 "$work/new/$rel")"
    manifest+=("$delivered  $rel")
    if [ ! -f "$host" ]; then
      changes+=("$rel")
      continue
    fi
    current="$(file_sha256 "$host")"
    if [ "$current" = "$delivered" ]; then
      continue
    fi
    base="$(baseline_hash "$rel")"
    if { [ -n "$base" ] && [ "$current" = "$base" ]; } || is_checkout_version "$rel" "$current"; then
      changes+=("$rel")
    elif [ -n "$base" ] && [ "$base" = "$delivered" ] && ! $REPLACE_MODIFIED; then
      # Edited here, but the release did not change it: the local edit stays.
      info "kept local change: $host"
    elif $REPLACE_MODIFIED; then
      changes+=("$rel")
    else
      conflicts+=("$rel")
    fi
  done < <(cd "$work/new" && find . -type f | sed 's#^\./##' | sort)

  if [ ${#conflicts[@]} -gt 0 ]; then
    rm -rf "$work"
    warn "These files were changed on this host and differ from release V$release:"
    for rel in "${conflicts[@]}"; do warn "  $(host_path "$rel")"; done
    fail "update stopped — nothing was changed.
       Settings belong in .env or config/, which updates never touch. Move your change there if possible,
       then run again with --replace-modified: the files above are replaced by the release version and
       the edited ones are kept in a gt-deployment-*.tar.gz backup first.
       Release version for comparison: https://github.com/grafioschtrader/grafioschtrader/tree/V$release/docker"
  fi

  if [ ${#changes[@]} -eq 0 ]; then
    info "Already up to date."
  else
    for rel in "${changes[@]}"; do
      if [ -f "$(host_path "$rel")" ]; then existing+=("$(parent_path "$rel")"); fi
    done
    if [ ${#existing[@]} -gt 0 ]; then
      local backup
      backup="gt-deployment-$(date +%F-%H%M%S).tar.gz"
      tar -czf "$backup" -C .. "${existing[@]}" \
        || { rm -rf "$work"; fail "the backup $backup could not be written — nothing was changed."; }
      info "$backup"
    fi
    # Write beside the target and rename: a running script is never overwritten in place.
    for rel in "${changes[@]}"; do
      host="$(host_path "$rel")"
      mkdir -p "$(dirname "$host")"
      cp "$work/new/$rel" "$host.gt-new"
      copy_mode "$work/new/$rel" "$host.gt-new"
      mv -f "$host.gt-new" "$host"
      info "updated: $host"
    done
  fi
  printf '%s\n' ${manifest[@]+"${manifest[@]}"} > "$DEPLOYMENT_MANIFEST"
  rm -rf "$work"

  # Without -q, so that grep reads the whole list and printf never dies of SIGPIPE under pipefail.
  if printf '%s\n' ${changes[@]+"${changes[@]}"} | grep -x 'docker/update.sh' >/dev/null; then
    info "update.sh itself was updated — continuing with the new version."
    exec env GT_DEPLOYMENT_REFRESHED=1 bash ./update.sh ${ORIG_ARGS[@]+"${ORIG_ARGS[@]}"}
  fi
}

PREVIOUS_VERSION="$(env_get GT_VERSION)"
if $DESKTOP; then
  # GT_VERSION=latest would follow a release whose images are not built yet.
  RELEASE="$(resolve_release "${TARGET:-${PREVIOUS_VERSION:-latest}}")"
  [ -n "$RELEASE" ] || fail "the newest release could not be determined — nothing was changed.
       Name the version explicitly, e.g. bash update.sh 0.40.7.1"
  TARGET="$RELEASE"
  check_desktop_release "$RELEASE"
fi
if $SKIP_FILES; then
  warn "--skip-files: the deployment files are left as they are."
elif [ "${GT_DEPLOYMENT_REFRESHED:-}" != 1 ]; then
  RELEASE="$(resolve_release "${TARGET:-${PREVIOUS_VERSION:-latest}}")"
  [ -n "$RELEASE" ] || fail "the newest release could not be determined — nothing was changed.
       Name the version explicitly (./update.sh 0.40.7.1), or run with --skip-files to update the images alone."
  refresh_deployment_files "$RELEASE" "$PREVIOUS_VERSION"
fi

# --------------------------------------------------------------------------
# 1c. DuckDNS address family
# --------------------------------------------------------------------------
# The choice in .env only takes effect through a docker-compose.yml that hands it
# to duckdns-update.sh. An older file runs the image's own updater, which always
# sends this host's IPv4 address, so the stack is not restarted with it.
DUCKDNS_MODE="$(env_get DUCKDNS_UPDATE_IP)"
case ",$(env_get COMPOSE_PROFILES),:$DUCKDNS_MODE" in
  *,duckdns,*:ipv4|*,duckdns,*:ipv6|*,duckdns,*:both)
    DUCKDNS_CONFIG="$(docker compose config duckdns 2>/dev/null)" \
      || fail "cannot read the DuckDNS service from docker-compose.yml — the stack was not restarted."
    grep -qE "^ +UPDATE_IP: \"?${DUCKDNS_MODE}\"?$" <<< "$DUCKDNS_CONFIG" \
      && grep -q '/etc/gt-duckdns-update.sh' <<< "$DUCKDNS_CONFIG" \
      || fail "docker-compose.yml does not hand DUCKDNS_UPDATE_IP=${DUCKDNS_MODE} to duckdns-update.sh,
       so the DuckDNS updater would send this host's IPv4 address. The stack was not restarted.
       Use the docker-compose.yml of a release that contains duckdns-update.sh." ;;
esac

# --------------------------------------------------------------------------
# 2. Backup set
# --------------------------------------------------------------------------
# Database migrations run automatically and cannot be undone, so the set is the
# only way back to the previous release (restore.sh). It is written before the
# target goes into .env, so its env and VERSION describe the installation as it was.
GT_VERSION="${TARGET:-${PREVIOUS_VERSION:-latest}}"
bold ""
bold "=== Updating Grafioschtrader to '$GT_VERSION' ==="
bold ""
bold "Backing up the database, .env and config/"
gt_backup_set "pre-$GT_VERSION"

# --------------------------------------------------------------------------
# 3. Target version
# --------------------------------------------------------------------------
if [ -n "$TARGET" ]; then
  env_set GT_VERSION "$TARGET"
fi

# --------------------------------------------------------------------------
# 4. Renamed configuration keys
# --------------------------------------------------------------------------
# config/ is mounted from the host and is never touched by an image update, so
# properties that moved from the gt. to the g. prefix (issue #75) have to be
# renamed here — the new code would otherwise ignore the old key and silently
# fall back to its built-in default. The compose file is the marker: it only
# passes the G_* container variables once the rename has landed.
# A desktop installation is newer than the rename, and the script needs bash 4.
MIGRATE=../util/shellscripts/gt_to_g_rename.sh
if ! $DESKTOP && grep -q 'G_JWT_SECRET' docker-compose.yml; then
  if [ ! -x "$MIGRATE" ]; then
    warn "gt_to_g_rename.sh was not found next to this installation."
    warn "Check config/application-production.properties for gt.* keys by hand."
  elif [ -f config/application-production.properties ]; then
    bold ""
    bold "Migrating renamed configuration keys"
    "$MIGRATE" --force -i config/application-production.properties \
      || fail "the configuration migration failed — no image was pulled, nothing was changed."
  fi
fi

# --------------------------------------------------------------------------
# 4b. Daily download schedule
# --------------------------------------------------------------------------
# Every GT installation ships with the same cron defaults, so without a change
# all of them query the free price and dividend providers in the same minute.
# This gives the installation its own slot, drawn in this host's local time and
# written as UTC (the backend evaluates every cron expression in UTC). It only
# fires while the schedule is still untouched — a time set by hand is never
# overwritten, and installations from before this feature are covered here.
# Set GT_CRON_RANDOMIZE=off to skip it.
RANDOMIZE=../util/shellscripts/gtcronrandom.sh
if [ -f config/application-production.properties ]; then
  if [ ! -f "$RANDOMIZE" ]; then
    warn "gtcronrandom.sh was not found next to this installation — the daily price"
    warn "and dividend jobs keep their current times."
  else
    bold ""
    bold "Daily download schedule"
    window=()
    # A desktop computer is often off at dawn: the chain moves to the morning.
    if $DESKTOP; then window=(--window-start 09:00); fi
    bash "$RANDOMIZE" --file config/application-production.properties ${window[@]+"${window[@]}"} \
      || warn "The cron randomization failed — the current times are kept."
  fi
fi

# --------------------------------------------------------------------------
# 5. New images: pull, or build from source
# --------------------------------------------------------------------------
bold ""
bold "Fetching the new images"
BUILD_FILES=(-f docker-compose.yml -f docker-compose.build.yml)
build_locally() {
  [ -d ../backend ] && [ -d ../frontend ] \
    || fail "cannot build: this is only the docker/ directory, the source is missing.
       Clone the full repository (git clone https://github.com/grafioschtrader/grafioschtrader.git)
       and run update.sh from its docker/ directory."
  # Building uses the source checked out next to this script. That source is
  # only the requested release if the checkout was updated first — otherwise the
  # previous release would be rebuilt and mislabelled with the new version.
  local src
  src="$(sed -n 's/.*<version>\([^<]*\)<\/version>.*/\1/p' ../backend/pom.xml | head -n 1)"
  if [ "$GT_VERSION" != "latest" ] && [ -n "$src" ] && [ "$src" != "$GT_VERSION" ]; then
    fail "the source here is version $src, but $GT_VERSION was requested.
       Update the source first, then run this script again:
         git -C .. fetch --depth 1 origin master && git -C .. reset --hard FETCH_HEAD"
  fi
  info "Building version ${src:-unknown} from source — this takes a while"
  info "(the Angular build needs ~4 GB RAM; expect 20-40 minutes on a Raspberry Pi)."
  docker compose "${BUILD_FILES[@]}" build
}

if $FORCE_BUILD; then
  build_locally
elif docker compose pull; then
  info "Published images fetched."
else
  warn "The images could not be downloaded."
  warn "Usually the GHCR packages are not public, or a proxy blocks ghcr.io."
  warn "See the 'unauthorized / denied when pulling' entry in README.md."
  if $DESKTOP; then
    fail "aborted — the images were not changed. Check the internet connection and run the update again."
  elif [ -t 0 ]; then
    read -r -p "Build the images from source instead? [y/N] " b
    case "${b:-N}" in [yY]*) build_locally ;; *) fail "aborted — nothing was changed." ;; esac
  else
    fail "aborted — nothing was changed. Run interactively to build from source instead."
  fi
fi

# --------------------------------------------------------------------------
# 6. Restart and wait for the migrations
# --------------------------------------------------------------------------
bold ""
bold "Restarting"
# A host with IPv6 gives it to the containers too; a network gains IPv6 only by
# being recreated, which compose cannot do while containers are attached to it.
if [ -f container-ipv6.sh ]; then
  # shellcheck source=container-ipv6.sh
  . ./container-ipv6.sh
  setup_container_ipv6
  if $CONTAINER_NETWORK_CHANGED; then
    info "Stopping the stack once to recreate its network with IPv6."
    docker compose down
  fi
fi
docker compose up -d

info "Waiting for the backend — a release with many migrations can take several minutes."
deadline=$(( $(date +%s) + 1800 ))
while :; do
  status="$(docker inspect -f '{{.State.Health.Status}}' \
             "$(docker compose ps -q backend)" 2>/dev/null || echo unknown)"
  [ "$status" = "healthy" ] && break
  if [ "$(date +%s)" -ge "$deadline" ]; then
    warn "The backend is still '$status' after 30 minutes. Check: docker compose logs -f backend"
    exit 1
  fi
  sleep 10
done
if [ -f container-ipv6.sh ]; then verify_container_ipv6; fi

# --------------------------------------------------------------------------
# 7. Report
# --------------------------------------------------------------------------
schema="$(docker compose exec -T mariadb \
  mariadb -uroot -p"$DB_ROOT_PASSWORD" -N -B "$DB_NAME" \
  -e 'select version from flyway_schema_history where success = 1 order by installed_rank desc limit 1' \
  < /dev/null 2>/dev/null || true)"
bold ""
bold "Grafioschtrader is running."
info "Images:  $GT_VERSION"
info "Schema:  ${schema:-unknown}"
info "Backup:  $GT_BACKUP_SET"
info "Log:     docker compose logs -f backend"

# Only a warning: stopping the update would withhold GT's own fixes from such a host as well. Other distributions are
# not judged, Docker runs GT there too.
(
  [ -r /etc/os-release ] || exit 0
  # shellcheck source=/dev/null
  . /etc/os-release
  case "${ID:-}:${VERSION_ID:-}" in
    debian:12|debian:13|ubuntu:22.04|ubuntu:24.04|ubuntu:26.04) ;;
    debian:*|ubuntu:*)
      warn "${PRETTY_NAME:-This system} is not a supported release (Debian 12 or 13, Ubuntu 22.04, 24.04 or 26.04)."
      warn "Releases out of support receive no security updates: upgrade this host." ;;
  esac
)
