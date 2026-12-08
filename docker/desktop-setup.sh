#!/usr/bin/env bash
#
# Sets up Grafioschtrader on Docker Desktop (macOS, or Windows through desktop-setup.ps1).
#
# Downloads the docker/ folder of the newest release into ~/Grafioschtrader (GT_HOME changes the
# folder), checks that the release supports Docker Desktop and that its images are published,
# then runs install.sh there. Later updates, backups and restores use the launchers in that
# folder (Update.command / update.cmd and the others).
#
# This file must work on its own: it runs before gt-portable.sh is downloaded, so it carries its
# own copies of the few helpers it needs. Like the other scripts it runs with the /bin/bash 3.2
# and the BSD tools of macOS and in Git Bash.
#
set -euo pipefail

GT_REPO_URL=https://github.com/grafioschtrader/grafioschtrader.git
GT_REPO_ARCHIVE=https://github.com/grafioschtrader/grafioschtrader/archive/refs/tags
GT_RELEASE_API=https://api.github.com/repos/grafioschtrader/grafioschtrader/releases/latest
GT_IMAGES="ghcr.io/grafioschtrader/grafioschtrader-backend ghcr.io/grafioschtrader/grafioschtrader-web"

bold()  { printf '\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
fail()  { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

sha256_of() {
  if command -v sha256sum >/dev/null 2>&1; then sha256sum < "$1" | cut -d' ' -f1; else shasum -a 256 < "$1" | cut -d' ' -f1; fi
}

# Copy of desktop_engine_check in gt-portable.sh, for a folder that holds no installation yet.
engine_check() {
  local context endpoint
  command -v docker >/dev/null 2>&1 \
    || fail "Docker was not found. Install Docker Desktop (https://docs.docker.com/desktop/), start it and try again."
  context="$(docker context show 2>/dev/null || echo unknown)"
  docker info >/dev/null 2>&1 \
    || fail "Docker does not answer (context '$context'). Start Docker Desktop, wait until it reports
       'Engine running', and try again."
  [ "$(docker info --format '{{.OSType}}' 2>/dev/null)" = linux ] \
    || fail "Docker Desktop runs Windows containers (context '$context'). Choose 'Switch to Linux containers'
       in the menu of the Docker Desktop icon and try again."
  endpoint="$(docker context inspect --format '{{.Endpoints.docker.Host}}' 2>/dev/null || true)"
  case "$endpoint" in
    "unix://$HOME/"*|npipe:////./pipe/dockerDesktopLinuxEngine) ;;
    npipe:////./pipe/docker_engine|unix:///var/run/docker.sock)
      [ "$(docker info --format '{{.OperatingSystem}}' 2>/dev/null)" = "Docker Desktop" ] \
        || fail "Docker context '$context' ($endpoint) is not Docker Desktop. Select it with
       'docker context use desktop-linux' and try again." ;;
    *) fail "Docker context '$context' points to ${endpoint:-an unknown engine}, not to Docker Desktop on this
       computer. Select it with 'docker context use desktop-linux' (and unset DOCKER_HOST) and try again." ;;
  esac
  docker compose up --help 2>/dev/null | grep -- '--wait-timeout' >/dev/null \
    || fail "this Docker Compose is too old (no 'up --wait-timeout'). Update Docker Desktop and try again."
  command -v curl >/dev/null 2>&1 || fail "curl was not found."
}

# The newest published release, as update.sh resolves it: the GitHub API, else the tags.
newest_release() {
  local tag=""
  tag="$(curl -fsSL "$GT_RELEASE_API" 2>/dev/null \
    | sed -n 's/.*"tag_name": *"V\([0-9][0-9.]*\)".*/\1/p' | head -n 1)" || tag=""
  if [ -z "$tag" ] && command -v git >/dev/null 2>&1; then
    tag="$(git ls-remote --tags --refs "$GT_REPO_URL" 2>/dev/null \
      | sed -n 's#.*refs/tags/V\([0-9][0-9.]*\)$#\1#p' | sort -t. -k1,1n -k2,2n -k3,3n -k4,4n | tail -n 1)" || tag=""
  fi
  printf '%s\n' "$tag"
}

bold "=== Grafioschtrader on Docker Desktop ==="
engine_check

# --------------------------------------------------------------------------
# Release and target folder
# --------------------------------------------------------------------------
VERSION="$(newest_release)"
[ -n "$VERSION" ] || fail "the newest release could not be determined. Check the internet connection and try again."
info "Newest release: $VERSION"

TARGET="${GT_HOME:-$HOME/Grafioschtrader}"
# desktop-setup.ps1 passes a Windows path.
if command -v cygpath >/dev/null 2>&1; then TARGET="$(cygpath -u "$TARGET")"; fi
if [ -f "$TARGET/docker/.env" ]; then
  fail "$TARGET already holds an installation. Update it with the Update launcher in $TARGET/docker
       (Update.command on macOS, update.cmd on Windows)."
fi
if [ -e "$TARGET" ] && [ -n "$(ls -A "$TARGET" 2>/dev/null)" ]; then
  fail "$TARGET exists and is not empty. Move it away, or choose another folder with GT_HOME=<folder>."
fi

# --------------------------------------------------------------------------
# Download and checks
# --------------------------------------------------------------------------
umask 077
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
info "Downloading release V$VERSION ..."
# Written by the shell, not by curl -o: the curl of Git for Windows is a native program, which
# cannot open a /tmp path while MSYS_NO_PATHCONV=1 is set.
curl -fsSL "$GT_REPO_ARCHIVE/V$VERSION.tar.gz" > "$WORK/release.tar.gz" \
  || fail "the download of release V$VERSION failed. Check the internet connection and try again."
members="$(tar -tzf "$WORK/release.tar.gz" 2>/dev/null)" || fail "the downloaded release is damaged. Try again."
# grep reads the whole list: grep -q would stop at the first match, printf would then die of
# SIGPIPE on a long list, and pipefail would turn the hit into a failure.
for needed in docker/docker-compose.desktop.yml docker/gt-portable.sh; do
  printf '%s\n' "$members" | grep "^[^/]*/$needed\$" >/dev/null \
    || fail "The newest release does not support Docker Desktop yet."
done
for image in $GT_IMAGES; do
  docker manifest inspect "$image:$VERSION" >/dev/null 2>&1 \
    || fail "The images of V$VERSION are not published yet. Run the setup again in about 30 minutes."
done

# --------------------------------------------------------------------------
# Unpack
# --------------------------------------------------------------------------
# The layout update.sh expects: docker/ with the two helpers in ../util/shellscripts.
mkdir "$WORK/tree"
wildcards=""
if tar --version 2>/dev/null | grep 'GNU tar' >/dev/null; then wildcards=--wildcards; fi
# shellcheck disable=SC2086  # an empty $wildcards must vanish
tar -xzf "$WORK/release.tar.gz" -C "$WORK/tree" --strip-components=1 $wildcards '*/docker/*' \
  '*/util/shellscripts/gt_to_g_rename.sh' '*/util/shellscripts/gtcronrandom.sh' \
  || fail "the release could not be unpacked."
# The record of the delivered files, with the selection of update.sh, so that the first update can
# tell a delivered file from one edited here.
(
  cd "$WORK/tree"
  find docker util -type f | sort | while IFS= read -r rel; do
    case "$rel" in docker/config/*|docker/.env) continue ;; esac
    printf '%s  %s\n' "$(sha256_of "$rel")" "$rel"
  done
) > "$WORK/manifest"
mv "$WORK/manifest" "$WORK/tree/docker/.gt-deployment.sha256"
mkdir -p "$TARGET"
cp -Rp "$WORK/tree/." "$TARGET/"
info "Installed the files of V$VERSION in $TARGET"

# --------------------------------------------------------------------------
# Install
# --------------------------------------------------------------------------
echo
cd "$TARGET/docker"
GT_VERSION="$VERSION" bash ./install.sh
