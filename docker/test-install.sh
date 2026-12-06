#!/usr/bin/env bash
# Installer regression checks with simulated host services and Compose results.
# Never contacts Docker, changes real services or downloads images.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
# The real platform, read before uname is stubbed.
host_os="$(uname -s)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
export PATH="$work/bin:$PATH" TEST_STATE="$work/state" TEST_LOG="$work/commands"

cat > "$work/bin/docker" <<'EOF'
#!/usr/bin/env bash
printf 'docker %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'compose version') exit 0 ;;
  # Like the Docker CLI (verified with Docker 29): DOCKER_HOST wins over
  # DOCKER_CONTEXT, which wins over the saved context; an unknown context fails.
  'context inspect --format {{.Endpoints.docker.Host}}')
    if [ -n "${DOCKER_HOST:-}" ]; then printf '%s\n' "$DOCKER_HOST"
    elif [ -n "${DOCKER_CONTEXT:-}" ]; then
      case "$DOCKER_CONTEXT" in
        remote) printf 'ssh://remote.invalid\n' ;;
        local) printf 'unix:///var/run/docker.sock\n' ;;
        *) exit 1 ;;
      esac
    else printf '%s\n' "$TEST_ENDPOINT"; fi ;;
  'compose config duckdns')
    printf 'services:\n  duckdns:\n    environment:\n'
    [ "$TEST_WIRED" = no ] || printf '      UPDATE_IP: ipv6\n'
    printf '    volumes:\n'
    [ "$TEST_WIRED" = no ] || printf '      - target: /etc/gt-duckdns-update.sh\n' ;;
  info)
    # Like docker.socket, this can start the daemon without enabling boot startup.
    touch "$TEST_STATE/active"
    ;;
  'info --format {{.MemTotal}}') printf '8227717120\n' ;;
  # Docker Desktop
  'info --format {{.OperatingSystem}}') printf '%s\n' "$TEST_OS" ;;
  'info --format {{.OSType}}') printf '%s\n' "$TEST_OSTYPE" ;;
  'context show') printf 'desktop-linux\n' ;;
  'compose up --help') printf '      --wait-timeout int   Maximum duration to wait for the project to be running|healthy\n' ;;
  'volume ls -q --filter label=com.docker.compose.project=grafioschtrader') printf '%s' "$TEST_VOLUMES" ;;
  'ps -a -q --filter label=com.docker.compose.project=grafioschtrader') ;;
  'compose config --format json web')
    if [ "$TEST_OVERRIDE" = no ]; then
      printf '{"services": {"web": {"ports": [{"target": 80, "published": "80"}, {"target": 443, "published": "443"}]}}}\n'
    else
      printf '{\n  "services": {\n    "web": {\n      "ports": [\n        {\n          "mode": "ingress",\n'
      printf '          "host_ip": "127.0.0.1",\n          "target": 80,\n          "published": "8080"\n        }\n'
      printf '      ]\n    }\n  }\n}\n'
    fi ;;
  'compose exec -T mariadb mariadb -uroot '*) printf '%s\n' "$TEST_ROWS" ;;
  'compose restart backend'|'compose --profile mailpit stop mailpit'|'compose --profile mailpit rm -f mailpit') ;;
  'compose ps -q backend') printf 'backend-id\n' ;;
  'inspect -f {{.State.Health.Status}} backend-id') printf 'healthy\n' ;;
  'compose pull --ignore-pull-failures') exit 0 ;;
  'compose config --images') printf 'test/backend\n' ;;
  'image inspect '*) exit "$TEST_IMAGE_MISSING" ;;
  'compose -f docker-compose.yml -f docker-compose.build.yml build') exit 0 ;;
  'compose up -d --wait --wait-timeout 1800' | \
  'compose -f docker-compose.yml -f docker-compose.build.yml up -d --wait --wait-timeout 1800')
    exit "$TEST_START_STATUS" ;;
  *) printf 'Unexpected Docker command: %s\n' "$*" >&2; exit 99 ;;
esac
EOF
cat > "$work/bin/systemctl" <<'EOF'
#!/usr/bin/env bash
printf 'systemctl %s\n' "$*" >> "$TEST_LOG"
case "$*" in
  'show docker.service --property=LoadState --value') printf '%s\n' "$TEST_LOAD_STATE" ;;
  'is-enabled docker.service')
    cat "$TEST_STATE/enabled"
    [ "$(cat "$TEST_STATE/enabled")" = enabled ] ;;
  'is-active --quiet docker.service') [ -f "$TEST_STATE/active" ] ;;
  'enable --now docker.service')
    [ "$TEST_ENABLE_STATUS" = 0 ] || exit "$TEST_ENABLE_STATUS"
    if [ "$TEST_ENABLE_EFFECTIVE" = yes ]; then
      printf 'enabled\n' > "$TEST_STATE/enabled"
      touch "$TEST_STATE/active"
    fi ;;
  *) exit 99 ;;
esac
EOF
cat > "$work/bin/id" <<'EOF'
#!/usr/bin/env bash
[ "$*" = -u ] || exit 99
printf '%s\n' "$TEST_UID"
EOF
cat > "$work/bin/sudo" <<'EOF'
#!/usr/bin/env bash
printf 'sudo %s\n' "$*" >> "$TEST_LOG"
exec "$@"
EOF
# A listener on every port listed in TEST_BUSY_PORTS; called as ss -Htln "sport = :PORT".
cat > "$work/bin/ss" <<'EOF'
#!/usr/bin/env bash
args="$*"
port="${args##*:}"
case " ${TEST_BUSY_PORTS:-} " in *" $port "*) printf 'LISTEN 0 4096 0.0.0.0:%s 0.0.0.0:*\n' "$port" ;; esac
exit 0
EOF
# Server mode on every runner unless a case sets TEST_UNAME: the scripts pick their platform branch
# from uname.
cat > "$work/bin/uname" <<'EOF'
#!/usr/bin/env bash
printf '%s\n' "${TEST_UNAME:-Linux}"
EOF
# The port checks of macOS (lsof) and Windows (netstat.exe, German state column).
cat > "$work/bin/lsof" <<'EOF'
#!/usr/bin/env bash
port="${2#-iTCP:}"
case " ${TEST_BUSY_PORTS:-} " in *" $port "*) exit 0 ;; esac
exit 1
EOF
cat > "$work/bin/netstat" <<'EOF'
#!/usr/bin/env bash
for port in ${TEST_BUSY_PORTS:-}; do
  printf '  TCP    0.0.0.0:%s           0.0.0.0:0              ABHÖREN         4\r\n' "$port"
done
EOF
# The schedule randomizer next to the installation folders records how it was called.
mkdir -p "$work/util/shellscripts"
cat > "$work/util/shellscripts/gtcronrandom.sh" <<'EOF'
#!/usr/bin/env bash
printf 'gtcronrandom %s\n' "$*" >> "$TEST_LOG"
EOF
cat > "$work/bin/ip" <<'EOF'
#!/usr/bin/env bash
[ "$*" = '-4 -o addr show scope global' ] || exit 0
for address in ${TEST_ADDRESSES:-}; do
  printf '2: eth0    inet %s/24 scope global eth0\n' "$address"
done
EOF
chmod +x "$work/bin/"*

fail() { printf 'FAIL: %s\n' "$*" >&2; cat "$work/output" >&2; exit 1; }
reset_case() {
  install_dir="$work/$1"
  mkdir -p "$install_dir" "$TEST_STATE"
  cp "$docker_dir/install.sh" "$docker_dir/gt-portable.sh" "$install_dir/"
  printf 'DB_PASSWORD=existing-secret\n' > "$install_dir/.env"
  printf 'disabled\n' > "$TEST_STATE/enabled"
  rm -f "$TEST_STATE/active"
  : > "$TEST_LOG"
  unset DOCKER_HOST DOCKER_CONTEXT
  export TEST_ENDPOINT=unix:///var/run/docker.sock TEST_LOAD_STATE=loaded TEST_UID=0
  export TEST_ENABLE_STATUS=0 TEST_ENABLE_EFFECTIVE=yes TEST_START_STATUS=0 TEST_IMAGE_MISSING=0
  export TEST_WIRED=yes TEST_UNAME=Linux TEST_OS=Ubuntu TEST_OSTYPE=linux TEST_VOLUMES="" TEST_OVERRIDE=yes TEST_ROWS=1
  unset GT_VERSION TEST_BUSY_PORTS
}
run_existing() {
  printf 'y\n' | bash "$install_dir/install.sh" > "$work/output" 2>&1
}
assert_no_success() {
  if grep -qE '=== Done! ===|Grafioschtrader is running' "$work/output"; then
    fail 'reported success after failure'
  fi
}
assert_no_host_changes() {
  if grep -q '^systemctl ' "$TEST_LOG"; then fail 'accessed unrelated host service'; fi
}

# Reproduce the Orange Pi: working socket activation, disabled boot service.
reset_case socket-only
run_existing
[ "$(cat "$TEST_STATE/enabled")" = enabled ] || fail 'left Docker disabled at boot'
[ -f "$TEST_STATE/active" ] || fail 'did not start Docker'
cmp "$install_dir/.env" <(printf 'DB_PASSWORD=existing-secret\n') || fail 'changed existing configuration'
grep -q 'Grafioschtrader is running' "$work/output" || fail 'missing healthy success'

reset_case already-enabled
printf 'enabled\n' > "$TEST_STATE/enabled"
touch "$TEST_STATE/active"
run_existing
if grep -q 'enable --now' "$TEST_LOG"; then fail 'unnecessarily changed running service'; fi

reset_case runtime-only
printf 'enabled-runtime\n' > "$TEST_STATE/enabled"
export TEST_UID=1000
run_existing
grep -qx 'sudo systemctl enable --now docker.service' "$TEST_LOG" || fail 'did not use admin privileges'
[ "$(cat "$TEST_STATE/enabled")" = enabled ] || fail 'accepted temporary enablement'

for failure in denied ineffective masked; do
  reset_case "$failure"
  case "$failure" in
    denied) export TEST_ENABLE_STATUS=1 ;;
    ineffective) export TEST_ENABLE_EFFECTIVE=no ;;
    masked) export TEST_LOAD_STATE=masked ;;
  esac
  if run_existing; then fail "accepted service failure: $failure"; fi
  if grep -q '^docker info$' "$TEST_LOG"; then fail 'socket activation hid service failure'; fi
  assert_no_success
done

# The installer follows the endpoint the CLI resolves: DOCKER_HOST overrides
# DOCKER_CONTEXT, which overrides the saved context.
reset_case remote-context
export DOCKER_CONTEXT=remote
run_existing || fail 'failed with DOCKER_CONTEXT=remote'
assert_no_host_changes
reset_case remote-host
export DOCKER_HOST=tcp://remote.invalid:2376
run_existing || fail 'failed with a remote DOCKER_HOST'
assert_no_host_changes
reset_case local-context-remote-host
export DOCKER_CONTEXT=local DOCKER_HOST=tcp://remote.invalid:2376
run_existing || fail 'failed with a local DOCKER_CONTEXT and a remote DOCKER_HOST'
assert_no_host_changes
for context in remote does-not-exist; do
  reset_case "local-host-$context"
  export DOCKER_CONTEXT="$context" DOCKER_HOST=unix:///var/run/docker.sock
  run_existing || fail "DOCKER_HOST did not override DOCKER_CONTEXT=$context"
  [ "$(cat "$TEST_STATE/enabled")" = enabled ] || fail "left the local Docker disabled with DOCKER_CONTEXT=$context"
done
for endpoint in unix:///run/user/1000/docker.sock unix:///home/test/.docker/desktop/docker.sock npipe:////./pipe/docker_engine; do
  reset_case "separate-$RANDOM"
  export TEST_ENDPOINT="$endpoint"
  run_existing
  assert_no_host_changes
done
reset_case non-systemd
export TEST_LOAD_STATE=not-found
run_existing
if grep -q 'enable --now' "$TEST_LOG"; then fail 'changed unavailable service'; fi

# Neither the existing-config path nor either fresh-install path may claim
# success if Compose reports an unhealthy service, an exit or a wait timeout.
reset_case existing-unhealthy
export TEST_START_STATUS=1
if run_existing; then fail 'accepted unhealthy existing installation'; fi
assert_no_success
for mode in prebuilt build; do
  reset_case "fresh-$mode"
  rm "$install_dir/.env"
  export TEST_START_STATUS=1
  [ "$mode" != build ] || export TEST_IMAGE_MISSING=1
  if printf '\nadmin@example.com\nn\n\ny\n' | bash "$install_dir/install.sh" > "$work/output" 2>&1; then
    fail "accepted unhealthy $mode installation"
  fi
  grep -q 'did not become ready' "$work/output" || fail "did not check $mode readiness"
  assert_no_success
done
# A docker-compose.yml that ignores the DuckDNS address family would start the
# image's IPv4 updater; such a file must not start the stack.
reset_case duckdns-unwired
printf 'COMPOSE_PROFILES=duckdns\nDUCKDNS_UPDATE_IP="ipv6"\nDB_PASSWORD=existing-secret\n' > "$install_dir/.env"
export TEST_WIRED=no
if run_existing; then fail 'started an updater that ignores DUCKDNS_UPDATE_IP'; fi
grep -q 'does not hand DUCKDNS_UPDATE_IP=ipv6' "$work/output" || fail 'missing DuckDNS wiring message'
if grep -q '^docker compose up' "$TEST_LOG"; then fail 'started the stack with an unwired updater'; fi
assert_no_success
reset_case duckdns-wired
printf 'COMPOSE_PROFILES=duckdns\nDUCKDNS_UPDATE_IP=ipv6\nDB_PASSWORD=existing-secret\n' > "$install_dir/.env"
run_existing || fail 'refused a wired DuckDNS updater'

# The LAN site is plain HTTP. Pressing Enter on a VPS, whose first address is the
# public one, must not publish the login unencrypted on the internet.
assert_lan_default() {
  reset_case "lan-$RANDOM"
  rm "$install_dir/.env"
  export TEST_ADDRESSES="$1"
  printf 'gt.example.org\n\n\nadmin@example.com\nn\n\n' | bash "$install_dir/install.sh" > "$work/output" 2>&1 \
    || fail "installation with addresses '$1' failed"
  [ "$(env_get GT_SITE_ADDRESS "$install_dir/.env")" = "$2" ] \
    || { grep GT_SITE_ADDRESS "$install_dir/.env" > "$work/output"; fail "addresses '$1' must give '$2'"; }
}
assert_lan_default '203.0.113.7' 'gt.example.org'
assert_lan_default '172.32.0.5' 'gt.example.org'
assert_lan_default '203.0.113.7 192.168.1.20' 'gt.example.org, http://192.168.1.20'
assert_lan_default '10.0.0.4' 'gt.example.org, http://10.0.0.4'
assert_lan_default '172.31.0.5' 'gt.example.org, http://172.31.0.5'

# Alternative ports in local mode: a number from 1024 to 65535, not the other published port and
# without a listener. The memory comes from the engine, and every value is read back unchanged.
reset_case busy-ports
rm "$install_dir/.env"
export TEST_BUSY_PORTS='80 443 8080'
printf '\nabc\n80\n8080\n9080\n9080\n\nadmin@example.com\nn\n\n' | bash "$install_dir/install.sh" > "$work/output" 2>&1 \
  || fail 'installation with busy ports failed'
[ "$(env_get GT_HTTP_PORT "$install_dir/.env")" = 9080 ] || fail 'wrong alternative HTTP port'
[ "$(env_get GT_HTTPS_PORT "$install_dir/.env")" = 8443 ] || fail 'wrong alternative HTTPS port'
for message in 'Enter a port number from 1024 to 65535.' 'Port 8080 is already in use' \
  'Port 9080 is already the other port of this installation.' 'Detected ~7846 MB memory for the containers'; do
  grep -qF "$message" "$work/output" || fail "missing '$message'"
done
case "$(env_get JAVA_OPTS "$install_dir/.env")" in -Xms*' '-Xmx*) ;; *) fail 'JAVA_OPTS not read back' ;; esac
reset_case ports-exhausted
rm "$install_dir/.env"
export TEST_BUSY_PORTS='80 8080'
if printf '\n\n' | bash "$install_dir/install.sh" > "$work/output" 2>&1; then fail 'continued without a free port'; fi
grep -q 'No port was entered.' "$work/output" || fail 'missing end-of-input message'
unset TEST_BUSY_PORTS

# Quoting of .env: what env_set writes, Compose and env_get read back as the same string.
quoting="$work/quoting.env"
printf '# comment\nKEEP=1\n' > "$quoting"
chmod 644 "$quoting"
for value in plain-value_1.2/3:4@5,6+7 'a b' 'pa$$ #w"rd' "it's" "it's \$HOME \"x\" \\n #" '' ' '; do
  env_set SECRET "$value" "$quoting"
  [ "$(env_get SECRET "$quoting")" = "$value" ] || fail "quoting round trip of '$value' gave '$(env_get SECRET "$quoting")'"
done
[ "$(grep -c '^SECRET=' "$quoting")" = 1 ] || fail 'env_set left more than one definition'
[ "$(head -n 2 "$quoting")" = "$(printf '# comment\nKEEP=1')" ] || fail 'env_set changed other lines'
[ "$(env_quote 'plain-value')" = 'plain-value' ] || fail 'quoted a plain value'
[ "$(env_quote 'a $b')" = "'a \$b'" ] || fail 'did not single-quote a value with $'
[ "$(env_quote "it's \$x")" = '"it'"'"'s $$x"' ] || fail 'wrong double quoting'
case "$host_os" in
  MINGW*|MSYS*|CYGWIN*) ;;
  *) case "$(ls -l "$quoting")" in -rw-------*) ;; *) fail '.env is not 0600 after env_set' ;; esac ;;
esac
# --------------------------------------------------------------------------
# Docker Desktop
# --------------------------------------------------------------------------
# A fresh folder on Docker Desktop, selected by uname (Darwin, MINGW64_NT-10.0) or, on Linux, by the
# engine (Docker Desktop for Linux). desktop-setup.sh passes the release number in GT_VERSION.
desktop_case() {
  reset_case "desktop-$1"
  rm -f "$install_dir/.env"
  mkdir -p "$install_dir/config"
  : > "$install_dir/config/application-production.properties"
  export TEST_UNAME="$2" GT_VERSION=0.40.6
  case "$2" in
    Darwin) export TEST_ENDPOINT="unix://$HOME/.docker/run/docker.sock" ;;
    MINGW*) export TEST_ENDPOINT=npipe:////./pipe/dockerDesktopLinuxEngine ;;
    *) export TEST_ENDPOINT="unix://$HOME/.docker/desktop/docker.sock" TEST_OS='Docker Desktop' ;;
  esac
}
run_desktop() {
  printf '%b' "$1" | bash "$install_dir/install.sh" > "$work/output" 2>&1
}
expect_env() {
  [ "$(env_get "$1" "$install_dir/.env")" = "$2" ] || fail "$1 is '$(env_get "$1" "$install_dir/.env")', expected '$2'"
  [ "$(grep -c "^$1=" "$install_dir/.env")" = 1 ] || fail "$1 is not written exactly once"
}
expect_log() { grep -qF -- "$1" "$TEST_LOG" || fail "missing command: $1"; }
expect_output() { grep -qF -- "$1" "$work/output" || fail "missing output: $1"; }
expect_desktop_env() {
  expect_env GT_PLATFORM desktop
  expect_env COMPOSE_FILE docker-compose.yml:docker-compose.desktop.yml
  expect_env COMPOSE_PATH_SEPARATOR :
  expect_env GT_CONTAINER_IPV6 off
  expect_env GT_ALLOWED_USERS 1
  expect_env GT_VERSION 0.40.6
  expect_env GT_SITE_ADDRESS :80
  assert_no_host_changes
}

# macOS, port 80 taken, local mailbox: 8080 is chosen, no domain and no DuckDNS question is asked.
desktop_case mac Darwin
export TEST_BUSY_PORTS='80'
run_desktop '8080\nadmin@example.com\n1\n\n' || fail 'the macOS desktop installation failed'
expect_desktop_env
expect_env GT_HTTP_PORT 8080
expect_env GT_MAILPIT_PORT 8025
for line in COMPOSE_PROFILES=mailpit MAIL_HOST=mailpit MAIL_PORT=1025 MAIL_USER=grafioschtrader@localhost.invalid \
    MAIL_PASSWORD= MAIL_SMTP_AUTH=false MAIL_SMTP_SSL=false MAIL_SMTP_STARTTLS=false; do
  expect_env "${line%%=*}" "${line#*=}"
done
expect_log "property_string = 'http://localhost:8080' WHERE property_name = 'g.public.base.url'"
expect_log 'docker compose restart backend'
expect_log 'gtcronrandom --file config/application-production.properties --window-start 09:00'
expect_output 'Open:  http://localhost:8080/grafioschtrader/'
expect_output 'Mailbox:  http://localhost:8025/'
expect_output 'Register first with admin@example.com: this installation allows 1 user(s)'
expect_output 'Update.command'
case "$host_os" in
  MINGW*|MSYS*|CYGWIN*) ;;
  *) case "$(ls -l "$install_dir/.env")" in -rw-------*) ;; *) fail '.env is not 0600' ;; esac ;;
esac
unset TEST_BUSY_PORTS

# Windows, port 80 free, SMTP: the address carries no port, an unchanged value needs no restart.
desktop_case windows MINGW64_NT-10.0-26100
export TEST_ROWS=0 TEST_BUSY_PORTS='8025'
run_desktop 'admin@example.com\n2\nsmtp.example.org\n587\nuser@example.org\np w$#\n\n' \
  || fail 'the Windows desktop installation failed'
expect_desktop_env
expect_env GT_HTTP_PORT 80
expect_env MAIL_SMTP_AUTH true
expect_env MAIL_SMTP_STARTTLS true
expect_env MAIL_PASSWORD 'p w$#'
if grep -q '^COMPOSE_PROFILES=mailpit' "$install_dir/.env"; then fail 'the mailbox profile is set with SMTP'; fi
if grep -q '^GT_MAILPIT_PORT=' "$install_dir/.env"; then fail 'a mailbox port is written with SMTP'; fi
expect_log "property_string = 'http://localhost' WHERE"
if grep -q 'compose restart backend' "$TEST_LOG"; then fail 'restarted the backend for an unchanged address'; fi
expect_output 'update.cmd'
unset TEST_BUSY_PORTS

# Docker Desktop for Linux is recognised by the engine; the local mailbox moves off a taken 8025.
desktop_case linux Linux
export TEST_BUSY_PORTS='8025'
run_desktop 'admin@example.com\n\n8026\n\n' || fail 'the Docker Desktop for Linux installation failed'
expect_desktop_env
expect_env GT_MAILPIT_PORT 8026

# Missing images: no offer to build from source.
desktop_case images Darwin
export TEST_IMAGE_MISSING=1
if run_desktop 'admin@example.com\n1\n\n'; then fail 'installed without the images'; fi
expect_output 'The images of V0.40.6 are not published yet'
if grep -q 'docker-compose.build.yml' "$TEST_LOG"; then fail 'built images on Docker Desktop'; fi

# The overlay must leave one published port on 127.0.0.1, checked before anything starts.
desktop_case override Darwin
export TEST_OVERRIDE=no
if run_desktop 'admin@example.com\n1\n\n'; then fail 'started with the ports of docker-compose.yml'; fi
expect_output 'would publish 2 port(s), 0 of them on 127.0.0.1'
if grep -q '^docker compose up -d --wait' "$TEST_LOG"; then fail 'started the stack'; fi

# A second installation on the same engine, Windows containers and a missing release number stop
# before .env is written.
desktop_case second Darwin
export TEST_VOLUMES=$'grafioschtrader_db_data\ngrafioschtrader_caddy_data\n'
if run_desktop 'admin@example.com\n1\n\n'; then fail 'installed over an existing installation'; fi
expect_output 'already holds a Grafioschtrader installation (volumes: grafioschtrader_db_data grafioschtrader_caddy_data)'
[ ! -f "$install_dir/.env" ] || fail '.env written next to another installation'
desktop_case wincontainers MINGW64_NT-10.0-26100
export TEST_OSTYPE=windows
if run_desktop 'admin@example.com\n1\n\n'; then fail 'installed on Windows containers'; fi
expect_output 'runs Windows containers'
[ ! -f "$install_dir/.env" ] || fail '.env written with Windows containers'
desktop_case noversion Darwin
unset GT_VERSION
if run_desktop 'admin@example.com\n1\n\n'; then fail 'installed without a release number'; fi
expect_output 'needs a release number'
[ ! -f "$install_dir/.env" ] || fail '.env written without a release number'

# Re-running with the kept configuration checks the overlay and the public address again; switching
# from the mailbox to SMTP stops the Mailpit container and keeps the release number of .env.
desktop_case keep Darwin
run_desktop 'admin@example.com\n1\n\n' || fail 'the first desktop installation failed'
unset GT_VERSION
: > "$TEST_LOG"
run_desktop 'y\n' || fail 'the re-run with the kept configuration failed'
expect_log 'docker compose config --format json web'
expect_log "property_string = 'http://localhost' WHERE"
: > "$TEST_LOG"
run_desktop 'n\nadmin@example.com\n2\nsmtp.example.org\n465\nuser@example.org\npw\n\n' || fail 'the switch to SMTP failed'
expect_log 'docker compose --profile mailpit stop mailpit'
expect_log 'docker compose --profile mailpit rm -f mailpit'
expect_env GT_VERSION 0.40.6
expect_env MAIL_HOST smtp.example.org

printf 'PASS: persistent autostart, endpoint precedence, service failures, readiness, DuckDNS wiring and LAN default\n'
printf 'PASS: alternative ports, engine memory and .env quoting\n'
printf 'PASS: Docker Desktop on macOS, Windows and Linux: overlay, mailbox, public address, preflight stops\n'
