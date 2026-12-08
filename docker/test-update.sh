#!/usr/bin/env bash
# Regression checks of the deployment-file refresh in update.sh, run against
# throw-away git repositories. Docker and the GitHub API are simulated; no
# container, image or remote repository is touched.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
export PATH="$work/bin:$PATH"
# Git for Windows is a native program: with MSYS_NO_PATHCONV=1 it cannot resolve /tmp/..., so the
# directory is used in its C:/... form there (PATH above keeps the MSYS form, whose separator is
# the colon). Elsewhere pwd -W fails and the path stays.
work="$(cd "$work" && { pwd -W 2>/dev/null || pwd; })"
export TEST_LOG="$work/commands" TEST_COMPARE="" TEST_BACKUP=stop TEST_MANIFEST=ok TEST_ARCHIVE=""
export GIT_CONFIG_NOSYSTEM=1 GIT_CONFIG_GLOBAL=/dev/null
export GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=test@example.invalid
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=test@example.invalid

cat > "$work/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf 'docker %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'compose version') exit 0 ;;
  # Only a docker-compose.yml that mounts duckdns-update.sh passes the address family on.
  'compose config duckdns')
    if grep -q gt-duckdns-update.sh docker-compose.yml; then
      printf '    environment:\n      UPDATE_IP: ipv6\n    volumes:\n      - target: /etc/gt-duckdns-update.sh\n'
    else
      printf '    environment:\n      SUBDOMAINS: example\n'
    fi ;;
  # The database backup is the first step after the checks under test: stop there, unless the
  # case needs the backup set, and then stop at the image pull that follows it.
  'compose up -d mariadb')
    [ "$TEST_BACKUP" = ok ] || { printf 'STOPPED-AT-BACKUP\n' >&2; exit 1; } ;;
  'compose ps -q mariadb') echo db-id ;;
  'compose ps -a -q backend') echo backend-id ;;
  'inspect -f {{.State.Health.Status}} db-id') echo healthy ;;
  'inspect -f {{.Config.Image}} backend-id') echo ghcr.io/grafioschtrader/grafioschtrader-backend:0.9.0 ;;
  'compose exec -T mariadb mariadb-dump '*) printf 'CREATE TABLE `t` (`id` int);\n' ;;
  'compose exec -T mariadb mariadb -uroot '*) echo 0.9.0 ;;
  'compose pull') printf 'STOPPED-AT-PULL\n' >&2; exit 1 ;;
  # Docker Desktop
  'context show') echo desktop-linux ;;
  'info') ;;
  'info --format {{.OSType}}') echo linux ;;
  'context inspect --format {{.Endpoints.docker.Host}}') echo npipe:////./pipe/dockerDesktopLinuxEngine ;;
  'compose up --help') echo '      --wait-timeout int   Maximum duration in seconds to wait' ;;
  'compose ps -a --format {{.Service}}') printf 'backend\nmariadb\nweb\n' ;;
  'manifest inspect '*) [ "$TEST_MANIFEST" = ok ] ;;
  *) printf 'Unexpected Docker command: %s\n' "$*" >&2; exit 99 ;;
esac
EOF
cat > "$work/bin/curl" <<'EOF'
#!/usr/bin/env bash
printf 'curl %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  *api.github.com/repos/grafioschtrader/grafioschtrader/compare/*)
    [ -n "$TEST_COMPARE" ] || exit 22
    printf '{"url": "https://api.github.invalid", "status": "%s", "ahead_by": 1}\n' "$TEST_COMPARE" ;;
  */archive/refs/tags/*.tar.gz)
    [ -n "$TEST_ARCHIVE" ] || exit 22
    cat "$TEST_ARCHIVE" ;;
  *) exit 22 ;;
esac
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2 2>/dev/null || true; exit 1; }

# A checkout holding the files update.sh refreshes. Each commit changes only
# docker-compose.yml, whose content names the commit.
new_repo() {
  repo="$work/$1"
  mkdir -p "$repo/docker" "$repo/util/shellscripts"
  cp "$docker_dir/update.sh" "$docker_dir/gt-portable.sh" "$repo/docker/"
  printf '#!/usr/bin/env bash\n' > "$repo/util/shellscripts/gt_to_g_rename.sh"
  printf '#!/usr/bin/env bash\n' > "$repo/util/shellscripts/gtcronrandom.sh"
  git -C "$repo" init -q -b master
}
commit_compose() {
  printf '%s\n' "$1" > "$repo/docker/docker-compose.yml"
  git -C "$repo" add -A
  git -C "$repo" commit -qm "$1"
}
write_env() {
  printf 'DB_ROOT_PASSWORD=test-root\nGT_VERSION=latest\n%s' "${2:-}" > "$1/docker/.env"
}
compose_is() { [ "$(cat "$1/docker/docker-compose.yml")" = "$2" ] || fail "docker-compose.yml is '$(cat "$1/docker/docker-compose.yml")', expected '$2'"; }
run_update() {
  local dir="$1"; shift
  : > "$TEST_LOG"
  if bash "$dir/docker/update.sh" "$@" > "$work/output" 2>&1; then fail 'update.sh did not stop at the simulated backup'; fi
}
expect_output() { grep -qF -- "$1" "$work/output" || fail "missing output '$1'"; }
expect_stopped_at_backup() { expect_output STOPPED-AT-BACKUP; }
expect_not_started() {
  if grep -q '^docker compose up -d' "$TEST_LOG"; then fail 'continued to the backup and restart'; fi
}

# The observed fault: install.sh from master, then update.sh replaced the newer
# docker-compose.yml with the release's, whose DuckDNS updater sends IPv4.
new_repo ahead
commit_compose release
git -C "$repo" tag V1.0.0
commit_compose newer
write_env "$repo"
run_update "$repo" 1.0.0
compose_is "$repo" newer
expect_output 'is newer than release V1.0.0 (ahead)'
expect_stopped_at_backup
ahead_repo="$repo"

new_repo diverged
commit_compose base
git -C "$repo" checkout -q -b local
commit_compose local
git -C "$repo" checkout -q master
commit_compose release
git -C "$repo" tag V1.0.0
git -C "$repo" checkout -q local
write_env "$repo"
run_update "$repo" 1.0.0
compose_is "$repo" local
expect_output '(diverged)'

new_repo behind
commit_compose older
commit_compose release
git -C "$repo" tag V1.0.0
git -C "$repo" checkout -q HEAD~1
write_env "$repo"
run_update "$repo" 1.0.0
compose_is "$repo" release
expect_output 'updated: docker-compose.yml'
expect_stopped_at_backup

# An earlier update recorded other hashes, but the file is still the checkout's:
# it was delivered by git, not edited here, and an older checkout is updated.
new_repo recorded-elsewhere
commit_compose older
commit_compose release
git -C "$repo" tag V1.0.0
git -C "$repo" checkout -q HEAD~1
write_env "$repo"
printf '%s  docker/docker-compose.yml\n' "$(printf 'ancient\n' | stream_sha256)" \
  > "$repo/docker/.gt-deployment.sha256"
run_update "$repo" 1.0.0
compose_is "$repo" release
expect_stopped_at_backup

# A real local edit still stops the update.
new_repo edited
commit_compose older
commit_compose release
git -C "$repo" tag V1.0.0
git -C "$repo" checkout -q HEAD~1
printf 'edited here\n' > "$repo/docker/docker-compose.yml"
write_env "$repo"
run_update "$repo" 1.0.0
compose_is "$repo" 'edited here'
expect_output 'changed on this host'
expect_not_started

# A shallow clone (git clone --depth 1, as the README describes) has no history:
# GitHub decides, and an undetermined position changes nothing.
shallow="$work/shallow"
git clone -q --depth 1 "file://$ahead_repo" "$shallow"
write_env "$shallow"
for status in ahead diverged; do
  TEST_COMPARE="$status" run_update "$shallow" 1.0.0
  compose_is "$shallow" newer
  expect_output "is newer than release V1.0.0 ($status)"
  grep -q "compare/V1.0.0...$(git -C "$shallow" rev-parse HEAD)" "$TEST_LOG" || fail 'did not ask GitHub to compare'
done
TEST_COMPARE="" run_update "$shallow" 1.0.0
compose_is "$shallow" newer
expect_output 'cannot tell whether this checkout'
expect_not_started
TEST_COMPARE=behind run_update "$shallow" 1.0.0
compose_is "$shallow" release

# The address family in .env must reach duckdns-update.sh, or the stack is not restarted.
new_repo duckdns
commit_compose 'duckdns without the address family'
write_env "$repo" $'COMPOSE_PROFILES=duckdns\nDUCKDNS_UPDATE_IP="ipv6"\n'
run_update "$repo" --skip-files
expect_output 'does not hand DUCKDNS_UPDATE_IP=ipv6 to duckdns-update.sh'
expect_not_started
commit_compose 'duckdns with - ./duckdns-update.sh:/etc/gt-duckdns-update.sh:ro'
run_update "$repo" --skip-files
expect_stopped_at_backup
write_env "$repo" $'COMPOSE_PROFILES=\nDUCKDNS_UPDATE_IP=ipv6\n'
commit_compose 'no duckdns service in use'
run_update "$repo" --skip-files
expect_stopped_at_backup

# Setting the target version rewrites only its own line: comments, blank lines, quoting, CRLF
# endings and the order of every other line stay byte for byte, and a duplicate disappears.
new_repo version
commit_compose release
printf '%s\n' '# kept comment' 'DB_ROOT_PASSWORD=test-root' '' "MAIL_PASSWORD='a \$b #c'" \
  'GT_VERSION=0.9.0' 'MAIL_HOST=smtp.example.org' 'GT_VERSION=latest' > "$repo/docker/.env"
printf 'CRLF_LINE=x\r\n' >> "$repo/docker/.env"
TEST_BACKUP=ok run_update "$repo" --skip-files 1.2.3
expect_output STOPPED-AT-PULL
printf '%s\n' '# kept comment' 'DB_ROOT_PASSWORD=test-root' '' "MAIL_PASSWORD='a \$b #c'" \
  'GT_VERSION=1.2.3' 'MAIL_HOST=smtp.example.org' > "$work/expected-env"
printf 'CRLF_LINE=x\r\n' >> "$work/expected-env"
cmp -s "$work/expected-env" "$repo/docker/.env" || { od -c "$repo/docker/.env" >&2; fail "GT_VERSION rewrote other lines of .env"; }
expect_output 'GT_VERSION is defined more than once in .env'
# The backup set was written before the target went into .env: it records the old state.
set_dir="$(ls -d "$repo"/docker/backups/pre-1.2.3-* 2>/dev/null | head -n 1)"
[ -n "$set_dir" ] || fail 'no backup set backups/pre-1.2.3-* was written'
[ "$(env_get GT_VERSION "$set_dir/env")" = latest ] || fail 'the backup set holds the new GT_VERSION'
[ "$(env_get image "$set_dir/VERSION")" = 0.9.0 ] || fail 'VERSION does not record the running image'
[ "$(env_get schema "$set_dir/VERSION")" = 0.9.0 ] || fail 'VERSION does not record the schema'
gzip -dc "$set_dir/database.sql.gz" | grep '^CREATE TABLE' >/dev/null || fail 'the set holds no dump'
if ls -d "$repo"/docker/backups/.incomplete-* >/dev/null 2>&1; then fail 'an incomplete set was left'; fi
if ls "$repo"/docker/gt-backup-* "$repo"/docker/gt-env-* >/dev/null 2>&1; then fail 'loose backup files were written'; fi

# --------------------------------------------------------------------------
# Docker Desktop: a non-git installation as desktop-setup.sh leaves it
# --------------------------------------------------------------------------
# Release tree V<version> with the given docker-compose.yml; the other files are the ones under test.
release_tree() {
  local dir="$work/rel-$1/grafioschtrader-$1"
  rm -rf "$work/rel-$1"
  mkdir -p "$dir/docker" "$dir/util/shellscripts"
  cp "$docker_dir/update.sh" "$docker_dir/gt-portable.sh" "$dir/docker/"
  printf '%s\n' "$2" > "$dir/docker/docker-compose.yml"
  if ${3:-true}; then printf 'services: {}\n' > "$dir/docker/docker-compose.desktop.yml"; fi
  printf '#!/usr/bin/env bash\ntouch "$(dirname "$0")/rename-called"\n' > "$dir/util/shellscripts/gt_to_g_rename.sh"
  printf '#!/usr/bin/env bash\nprintf "%%s\\n" "$*" > "$(dirname "$0")/cron-args"\n' > "$dir/util/shellscripts/gtcronrandom.sh"
  chmod +x "$dir/util/shellscripts/"*.sh
  (cd "$work/rel-$1" && tar -czf - "grafioschtrader-$1") > "$work/rel-$1.tar.gz"
}
desktop_install() {
  local src="$work/rel-1.0.0/grafioschtrader-1.0.0" rel
  desk="$work/desk"
  rm -rf "$desk"
  cp -R "$src" "$desk"
  (cd "$desk" && for rel in docker/* util/shellscripts/*; do
     if [ -f "$rel" ]; then printf '%s  %s\n' "$(file_sha256 "$rel")" "$rel"; fi
   done) > "$desk/docker/.gt-deployment.sha256"
  mkdir -p "$desk/docker/config"
  printf 'gt.eod.cron.quotation=0 54 05 * * ?\n' > "$desk/docker/config/application-production.properties"
  printf 'DB_ROOT_PASSWORD=test-root\nGT_PLATFORM=desktop\nGT_VERSION=1.0.0\n' > "$desk/docker/.env"
}
release_tree 1.0.0 'compose G_JWT_SECRET 1.0.0'
release_tree 1.1.0 'compose G_JWT_SECRET 1.1.0'
desktop_install

# Images of the target not published yet: nothing changes.
TEST_MANIFEST=missing TEST_ARCHIVE="$work/rel-1.1.0.tar.gz" run_update "$desk" 1.1.0
expect_output 'images of V1.1.0 are not published yet'
compose_is "$desk" 'compose G_JWT_SECRET 1.0.0'
[ "$(env_get GT_VERSION "$desk/docker/.env")" = 1.0.0 ] || fail 'GT_VERSION changed without the images'
expect_not_started

# A release without desktop support: nothing changes.
release_tree 1.1.0 'compose G_JWT_SECRET 1.1.0' false
TEST_ARCHIVE="$work/rel-1.1.0.tar.gz" run_update "$desk" 1.1.0
expect_output 'does not support Docker Desktop'
compose_is "$desk" 'compose G_JWT_SECRET 1.0.0'
expect_not_started

# The changed release file arrives without a conflict, the version is pinned, the rename script is
# skipped and the schedule window starts in the morning.
release_tree 1.1.0 'compose G_JWT_SECRET 1.1.0'
TEST_BACKUP=ok TEST_ARCHIVE="$work/rel-1.1.0.tar.gz" run_update "$desk" 1.1.0
expect_output STOPPED-AT-PULL
compose_is "$desk" 'compose G_JWT_SECRET 1.1.0'
[ "$(env_get GT_VERSION "$desk/docker/.env")" = 1.1.0 ] || fail 'GT_VERSION was not pinned to 1.1.0'
[ ! -e "$desk/util/shellscripts/rename-called" ] || fail 'gt_to_g_rename.sh ran on Docker Desktop'
grep -q -- '--window-start 09:00' "$desk/util/shellscripts/cron-args" || fail 'the desktop window was not passed'
if grep -q 'Build the images' "$work/output"; then fail 'offered a build from source on Docker Desktop'; fi
grep -q 'docker manifest inspect ghcr.io/grafioschtrader/grafioschtrader-web:1.1.0' "$TEST_LOG" \
  || fail 'did not check the web image'

printf 'PASS: newer, diverged, older, recorded, edited and shallow checkouts; DuckDNS wiring; .env rewrite;\n'
printf '      backup set; Docker Desktop pinning, image and release checks\n'
