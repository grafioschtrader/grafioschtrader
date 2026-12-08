#!/usr/bin/env bash
# Regression checks of desktop-setup.sh with a simulated Docker Desktop and a release archive built
# here. The install.sh of that archive only records how it was started.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
export PATH="$work/bin:$PATH" TEST_LOG="$work/commands" TEST_MANIFEST=ok TEST_ARCHIVE="$work/release.tar.gz"
export TEST_ENDPOINT="unix://$HOME/.docker/run/docker.sock"

cat > "$work/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf 'docker %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'context show') echo desktop-linux ;;
  info) ;;
  'info --format {{.OSType}}') echo linux ;;
  'context inspect --format {{.Endpoints.docker.Host}}') printf '%s\n' "$TEST_ENDPOINT" ;;
  'compose up --help') echo '      --wait-timeout int   Maximum duration to wait' ;;
  'manifest inspect '*) [ "$TEST_MANIFEST" = ok ] ;;
  *) printf 'Unexpected Docker command: %s\n' "$*" >&2; exit 99 ;;
esac
EOF
cat > "$work/bin/curl" <<'EOF'
#!/usr/bin/env bash
printf 'curl %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  *api.github.com/repos/grafioschtrader/grafioschtrader/releases/latest*)
    printf '{\n  "url": "x",\n  "tag_name": "V1.2.3",\n  "name": "V1.2.3"\n}\n' ;;
  *archive/refs/tags/V1.2.3.tar.gz) cat "$TEST_ARCHIVE" ;;
  *) exit 22 ;;
esac
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2 2>/dev/null || true; exit 1; }

# Release V1.2.3 with or without Docker Desktop support. A second argument adds that many files
# under backend/, archived after docker/, so that the list of members is as long as a real one.
build_release() {
  local tree="$work/rel/grafioschtrader-1.2.3" i names=""
  rm -rf "$work/rel"
  mkdir -p "$tree/docker/config" "$tree/util/shellscripts" "$tree/backend"
  i=0
  while [ "$i" -lt "${2:-0}" ]; do names="$names filler-file-of-a-long-release-listing-$i.java"; i=$((i + 1)); done
  # shellcheck disable=SC2086  # one word per file name
  if [ -n "$names" ]; then (cd "$tree/backend" && touch $names); fi
  cp "$docker_dir/gt-portable.sh" "$tree/docker/"
  printf 'services: {}\n' > "$tree/docker/docker-compose.yml"
  if $1; then printf 'services: {}\n' > "$tree/docker/docker-compose.desktop.yml"; fi
  printf 'gt.eod.cron.quotation=0 54 05 * * ?\n' > "$tree/docker/config/application-production.properties"
  printf '#!/usr/bin/env bash\nprintf "install GT_VERSION=%%s in %%s\\n" "$GT_VERSION" "$PWD" >> "$TEST_LOG"\n' \
    > "$tree/docker/install.sh"
  printf '#!/usr/bin/env bash\n' > "$tree/util/shellscripts/gtcronrandom.sh"
  printf '#!/usr/bin/env bash\n' > "$tree/util/shellscripts/gt_to_g_rename.sh"
  printf 'not part of an installation\n' > "$tree/backend/pom.xml"
  (cd "$work/rel" && tar -czf - grafioschtrader-1.2.3/docker grafioschtrader-1.2.3/util \
    grafioschtrader-1.2.3/backend) > "$TEST_ARCHIVE"
}
run_setup() {
  : > "$TEST_LOG"
  GT_HOME="$work/$1" bash "$docker_dir/desktop-setup.sh" > "$work/output" 2>&1
}
expect_output() { grep -qF -- "$1" "$work/output" || fail "missing output '$1'"; }

# The folder receives docker/ and the two helpers in the layout of update.sh, with a manifest of
# the delivered files without config/, and install.sh runs there with the release number.
build_release true
run_setup gt || fail 'the setup failed'
target="$work/gt"
for file in docker/docker-compose.yml docker/docker-compose.desktop.yml docker/install.sh \
    docker/config/application-production.properties util/shellscripts/gtcronrandom.sh util/shellscripts/gt_to_g_rename.sh; do
  [ -f "$target/$file" ] || fail "$file is missing in the installation folder"
done
[ ! -e "$target/backend" ] || fail 'the source tree was unpacked as well'
manifest="$target/docker/.gt-deployment.sha256"
[ -f "$manifest" ] || fail 'no manifest was written'
expected="$(file_sha256 "$target/docker/docker-compose.desktop.yml")  docker/docker-compose.desktop.yml"
grep -qxF "$expected" "$manifest" || fail 'the manifest lacks the overlay'
grep -q '  util/shellscripts/gtcronrandom.sh$' "$manifest" || fail 'the manifest lacks the helpers'
if grep -q 'docker/config/' "$manifest"; then fail 'the manifest lists config/'; fi
grep -q "^install GT_VERSION=1.2.3 in .*/gt/docker\$" "$TEST_LOG" || fail "install.sh was not started: $(cat "$TEST_LOG")"

# An installed folder points to the Update launcher, any other content stops the setup.
if run_setup gt; then fail 'set up over an installation'; fi
touch "$target/docker/.env"
if run_setup gt; then fail 'set up over an installation with .env'; fi
expect_output 'already holds an installation'
mkdir -p "$work/other"
touch "$work/other/notes.txt"
if run_setup other; then fail 'set up in a non-empty folder'; fi
expect_output 'exists and is not empty'

# A release without Docker Desktop support and unpublished images stop before the folder is made.
build_release false
if run_setup old; then fail 'set up a release without desktop support'; fi
expect_output 'does not support Docker Desktop yet'
[ ! -e "$work/old" ] || fail 'the folder was created for an unsupported release'
build_release true
if TEST_MANIFEST=missing run_setup early; then fail 'set up without published images'; fi
expect_output 'The images of V1.2.3 are not published yet'
[ ! -e "$work/early" ] || fail 'the folder was created without images'

# A real release lists thousands of members after docker/. The check must still find the overlay:
# grep -q stopped at the first match, printf died of SIGPIPE and pipefail reported the release as
# one without Docker Desktop support.
build_release true 3000
run_setup large || fail "a long release was rejected: $(cat "$work/output")"
[ -f "$work/large/docker/docker-compose.desktop.yml" ] || fail 'a long release was not installed'

# Another engine stops the setup.
if TEST_ENDPOINT=tcp://remote.invalid:2376 run_setup remote; then fail 'set up on a remote engine'; fi
expect_output 'not to Docker Desktop on this'

printf 'PASS: layout, manifest, release number, folder guards, release and image checks, long release, engine check\n'
