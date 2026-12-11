#!/usr/bin/env bash
#
# Grafioschtrader Docker installer.
# Asks a few questions, generates secrets, writes .env and starts the stack.
# Safe to re-run: an existing .env can be kept or reconfigured.
#
set -euo pipefail
cd "$(dirname "$0")"
[ -f gt-portable.sh ] || { printf 'ERROR: gt-portable.sh is missing next to install.sh.\n' >&2; exit 1; }
# shellcheck source=gt-portable.sh
. ./gt-portable.sh

bold()  { printf '\033[1m%s\033[0m\n' "$*"; }
info()  { printf '  %s\n' "$*"; }
warn()  { printf '\033[33m  ! %s\033[0m\n' "$*"; }
fail()  { printf '\033[31mERROR: %s\033[0m\n' "$*" >&2; exit 1; }

# --------------------------------------------------------------------------
# Preflight
# --------------------------------------------------------------------------
command -v docker >/dev/null 2>&1 \
  || fail "docker is not installed. See https://docs.docker.com/engine/install/"
docker compose version >/dev/null 2>&1 \
  || fail "the 'docker compose' plugin is missing. See https://docs.docker.com/compose/install/"

# Check before docker info: socket activation can hide a disabled boot service.
# Never change a local service when the CLI targets a remote engine, Docker
# Desktop or a rootless/user-owned socket. Without a name, 'docker context
# inspect' resolves the endpoint the CLI itself uses: DOCKER_HOST before
# DOCKER_CONTEXT before the saved context.
ensure_docker_autostart() {
  local endpoint state
  local -a admin=()
  endpoint="$(docker context inspect --format '{{.Endpoints.docker.Host}}')" \
    || fail "cannot determine the current Docker endpoint."
  case "$endpoint" in
    unix:///var/run/docker.sock|unix:///run/docker.sock) ;;
    *) info "Docker uses a remote or separately managed endpoint; arrange its automatic startup on the engine host."
       return 0 ;;
  esac
  state="$(systemctl show docker.service --property=LoadState --value 2>/dev/null || true)"
  if [ "$state" = masked ]; then
    fail "docker.service is masked. Resolve this with the host administrator before installing."
  elif [ "$state" != loaded ]; then
    warn "No local systemd Docker service found. Ensure Docker starts automatically on this host."
    return 0
  fi
  state="$(systemctl is-enabled docker.service 2>/dev/null || true)"
  if [ "$state" = enabled ] && systemctl is-active --quiet docker.service; then
    return 0
  fi
  if [ "$(id -u)" != 0 ]; then
    command -v sudo >/dev/null 2>&1 \
      || fail "Docker needs boot startup enabled. Run 'sudo systemctl enable --now docker.service', then retry."
    admin=(sudo)
  fi
  info "Enabling Docker at boot and starting it now (administrator privileges may be required)."
  ${admin[@]+"${admin[@]}"} systemctl enable --now docker.service \
    || fail "could not enable/start Docker. Check 'systemctl status docker.service' and retry."
  [ "$(systemctl is-enabled docker.service 2>/dev/null || true)" = enabled ] \
    && systemctl is-active --quiet docker.service \
    || fail "Docker must be running and persistently enabled before installation can continue."
}

# Docker Desktop (macOS, Windows, also Docker Desktop for Linux) gets a local-only installation
# (README, 'macOS and Windows'). An existing .env keeps its mode; a missing key means a server.
# On Linux ensure_docker_autostart runs before the docker info probe, see above.
detect_platform() {
  case "$(uname -s)" in Darwin|MINGW*|MSYS*|CYGWIN*) PLATFORM=desktop; return 0 ;; esac
  ensure_docker_autostart
  if [ "$(docker info --format '{{.OperatingSystem}}' 2>/dev/null)" = "Docker Desktop" ]; then
    PLATFORM=desktop
  else
    PLATFORM=server
  fi
}

if [ -f .env ]; then
  PLATFORM="$(env_get GT_PLATFORM)"
  PLATFORM="${PLATFORM:-server}"
  [ "$PLATFORM" = desktop ] || ensure_docker_autostart
else
  detect_platform
fi
DESKTOP=false
[ "$PLATFORM" != desktop ] || DESKTOP=true
if $DESKTOP; then
  desktop_engine_check install
else
  docker info >/dev/null 2>&1 \
    || fail "cannot talk to the Docker daemon. Is it running? (You may need to add your user to the 'docker' group.)"
fi

# The DuckDNS address family only takes effect through a docker-compose.yml that
# hands it to duckdns-update.sh. An older file (e.g. brought back by an update to
# an older release) runs the image's own updater, which always sends this host's
# IPv4 address. Such a file must not start the updater.
check_duckdns_wiring() {
  local mode config
  case ",$(env_get COMPOSE_PROFILES)," in *,duckdns,*) ;; *) return 0 ;; esac
  mode="$(env_get DUCKDNS_UPDATE_IP)"
  # duckdns-update.sh refuses an empty or unknown mode by itself.
  case "$mode" in ipv4|ipv6|both) ;; *) return 0 ;; esac
  config="$(docker compose "$@" config duckdns 2>/dev/null)" \
    || fail "cannot read the DuckDNS service from docker-compose.yml. Check 'docker compose config duckdns'."
  grep -qE "^ +UPDATE_IP: \"?${mode}\"?$" <<< "$config" && grep -q '/etc/gt-duckdns-update.sh' <<< "$config" \
    || fail "docker-compose.yml does not hand DUCKDNS_UPDATE_IP=${mode} to duckdns-update.sh, so the
       DuckDNS updater would send this host's IPv4 address. Nothing was started. Restore the file of this
       checkout (git -C .. checkout -- docker/docker-compose.yml) or use the docker/ directory of a newer release."
}

# Compose waits for MariaDB/backend healthchecks and for the other services to
# run. A failed start or timeout must not reach either installation success message.
start_stack() {
  check_duckdns_wiring "$@"
  # A network gains IPv6 only by being recreated, which compose cannot do while
  # containers are attached to it.
  if [ -f container-ipv6.sh ]; then
    # shellcheck source=container-ipv6.sh
    . ./container-ipv6.sh
    setup_container_ipv6
    if $CONTAINER_NETWORK_CHANGED; then
      info "Stopping the stack once to recreate its network with IPv6."
      docker compose "$@" down || fail "could not stop the stack to recreate its network. Check 'docker compose ps -a'."
    fi
  fi
  info "Starting Grafioschtrader and waiting for its healthchecks (up to 30 minutes)."
  info "The first start runs database migrations. Follow progress with: docker compose logs -f backend"
  docker compose "$@" up -d --wait --wait-timeout 1800 \
    || fail "Grafioschtrader did not become ready. Check 'docker compose ps -a' and 'docker compose logs backend mariadb web'."
  if [ -f container-ipv6.sh ]; then verify_container_ipv6; fi
}

# The desktop overlay must leave web with one published port, on 127.0.0.1. A Compose without the
# !override merge tag keeps the three ports of docker-compose.yml and fails here, before any start.
verify_desktop_ports() {
  local json published local_ip
  json="$(docker compose config --format json web 2>/dev/null)" \
    || fail "cannot read the Compose configuration. Check 'docker compose config'."
  published="$(printf '%s\n' "$json" | { grep -oE '"published": *"?[0-9]' || true; } | wc -l | tr -d ' ')"
  local_ip="$(printf '%s\n' "$json" | { grep -oE '"host_ip": *"127\.0\.0\.1"' || true; } | wc -l | tr -d ' ')"
  [ "$published" = 1 ] && [ "$local_ip" = 1 ] \
    || fail "the web service would publish $published port(s), $local_ip of them on 127.0.0.1, instead of exactly one
       on 127.0.0.1. Update Docker Desktop (the overlay needs the Compose merge tag !override)."
}

# Password-reset links and passkeys need the address the browser uses. The backend caches the global
# parameters, so a changed value takes effect only after a restart.
desktop_public_base_url() {
  local changed
  changed="$(apply_public_base_url)" || { warn "g.public.base.url could not be set; password-reset links stay incomplete."; return 0; }
  if [ "${changed:-0}" != 0 ]; then
    info "Restarting the backend so that it uses its new public address."
    docker compose restart backend >/dev/null || fail "could not restart the backend. Check 'docker compose ps -a'."
    wait_healthy backend 900 || fail "the backend did not become ready again. Check 'docker compose logs backend'."
  fi
}

# Stops the local mailbox when the configuration no longer uses it. Its volume, and the messages in
# it, stay for a later switch back.
stop_dropped_mailpit() {
  case ",$(env_get COMPOSE_PROFILES)," in *,mailpit,*) ;; *) return 0 ;; esac
  case ",$1," in *,mailpit,*) return 0 ;; esac
  docker compose --profile mailpit stop mailpit >/dev/null 2>&1 || true
  docker compose --profile mailpit rm -f mailpit >/dev/null 2>&1 || true
}

gen_secret() {
  local len="$1"
  if command -v openssl >/dev/null 2>&1; then
    openssl rand -base64 48 | tr -d '/+=\n' | head -c "$len"
  else
    head -c 64 /dev/urandom | base64 | tr -d '/+=\n' | head -c "$len"
  fi
}

# Give this installation its own time slot for the daily download of prices and
# dividends, so that not every GT instance world-wide queries the free data
# providers in the same minute. It only fires while the schedule in
# config/application-production.properties is still untouched, so a time set by
# hand is never overwritten. The anchor is drawn in this host's local time; the
# written values are UTC, because the backend evaluates all cron expressions in
# UTC. Set GT_CRON_RANDOMIZE=off to skip it.
randomize_cron() {
  local script=../util/shellscripts/gtcronrandom.sh
  local config=config/application-production.properties
  [ -f "$config" ] || return 0
  if [ ! -f "$script" ]; then
    warn "gtcronrandom.sh was not found next to this installation — the daily price"
    warn "and dividend jobs keep the default times. Set gt.eod.cron.quotation and"
    warn "gt.dividend.update.data in $config by hand."
    return 0
  fi
  local -a window=()
  # A desktop computer is often off at dawn: the chain moves to the morning.
  if $DESKTOP; then window=(--window-start 09:00); fi
  bash "$script" --file "$config" ${window[@]+"${window[@]}"} \
    || warn "The cron randomization failed — the default times are kept."
}

# IPv4 addresses of this host's own interfaces, without loopback, link-local
# (which some images assign with scope global) and the bridges Docker creates.
# A host on two networks (Ethernet intranet, WLAN uplink) lists each of them.
lan_candidates() {
  if command -v ip >/dev/null 2>&1; then
    ip -4 -o addr show scope global 2>/dev/null \
      | awk '$2 !~ /^(docker[0-9]*|br-.*|veth.*)$/ { sub(/\/.*/, "", $4); print $4 }'
  else
    hostname -I 2>/dev/null | tr ' ' '\n' | grep -E '^[0-9.]+$'
  fi | grep -v '^169\.254\.' || true
}

# Asks for a host port until the answer is a number from 1024 to 65535 that differs from OTHER,
# the other port this installation publishes, and has no listener yet. Prompts go to standard
# error, the chosen port to standard output. Ends the installation when the input runs out.
ask_free_port() {
  local prompt="$1" default="$2" other="$3" answer
  while true; do
    read -r -p "$prompt [$default]: " answer || fail "No port was entered."
    answer="${answer:-$default}"
    if ! [[ "$answer" =~ ^[0-9]+$ ]] || (( 10#$answer < 1024 || 10#$answer > 65535 )); then
      warn "Enter a port number from 1024 to 65535." >&2
    elif (( 10#$answer == 10#$other )); then
      warn "Port $answer is already the other port of this installation." >&2
    elif port_in_use "$answer"; then
      warn "Port $answer is already in use on this machine." >&2
    else
      printf '%s\n' "$((10#$answer))"
      return 0
    fi
  done
}

valid_ipv4() {
  local octet
  local -a octets
  [[ "$1" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || return 1
  IFS=. read -r -a octets <<< "$1"
  for octet in "${octets[@]}"; do (( 10#$octet <= 255 )) || return 1; done
  [[ "$1" != 127.* && "$1" != 169.254.* ]]
}

private_ipv4() {
  [[ "$1" =~ ^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.) ]]
}

# With a domain, Caddy serves only that name over HTTPS and redirects every HTTP
# request to it — also one addressed to the LAN IP, which has no certificate. A
# second site http://<LAN address>/ keeps Grafioschtrader reachable inside the
# network, as with the classic installation. That site is plain HTTP, so only a
# private address is offered: on a VPS the first address is the public one, and
# pressing Enter would publish the login unencrypted on the internet.
choose_lan_address() {
  local candidates candidate default="" answer
  candidates="$(lan_candidates | paste -sd' ' -)"
  for candidate in $candidates; do
    if private_ipv4 "$candidate"; then default="$candidate"; break; fi
  done
  info "Inside the local network Grafioschtrader can also be served over plain HTTP"
  info "at http://<LAN address>/ (unencrypted; the domain keeps HTTPS)."
  [ -z "$candidates" ] || info "Addresses of this host: ${candidates}"
  while true; do
    read -r -p "LAN address for http://<address>/ [${default:--}], '-' for none: " answer
    answer="${answer:-${default:--}}"
    if [ "$answer" = - ]; then LAN_ADDRESS=""; return 0; fi
    if valid_ipv4 "$answer"; then break; fi
    warn "Enter an IPv4 address of this host outside 127.0.0.0/8 and 169.254.0.0/16, or '-'."
  done
  case " $candidates " in
    *" $answer "*) ;;
    *) warn "$answer is not assigned to an interface of this host; the LAN site answers only requests to it." ;;
  esac
  private_ipv4 "$answer" \
    || warn "$answer is no private address: Grafioschtrader, including the login, will be reachable over unencrypted HTTP there."
  LAN_ADDRESS="$answer"
}

# Never infer inbound reachability from an outbound connection: DS-Lite hosts
# can reach IPv4 services while only accepting incoming connections over IPv6.
choose_duckdns_mode() {
  local choice
  info "How can this server be reached from the internet?"
  info "  1) IPv4 only — public IPv4 with router port forwarding (NAT)"
  info "  2) IPv6 only — e.g. DS-Lite / no incoming public IPv4"
  info "  3) Both IPv4 and IPv6 — both paths must reach this server"
  while true; do
    read -r -p "DuckDNS address updates [1/2/3, no default]: " choice
    case "$choice" in
      1) DUCKDNS_UPDATE_IP=ipv4; break ;;
      2) DUCKDNS_UPDATE_IP=ipv6; break ;;
      3) DUCKDNS_UPDATE_IP=both; break ;;
      *) warn "Choose 1, 2 or 3 explicitly." ;;
    esac
  done
  if [ "$DUCKDNS_UPDATE_IP" != ipv6 ]; then
    info "Forward TCP ports 80/443 from the router to this host's LAN IPv4 address."
  fi
  if [ "$DUCKDNS_UPDATE_IP" != ipv4 ]; then
    info "Allow incoming TCP 80/443 in the router's IPv6 firewall for THIS host."
    info "The AAAA record must point to this host, not the router's IPv6 address."
    info "The updater uses the host's outgoing IPv6 address; use a stable address"
    info "and make sure the firewall permits it, also after a prefix change."
  fi
  info "Remove obsolete A/AAAA records for unreachable address families in DuckDNS."
  info "Selecting one family does not delete the other family's existing record."
}

# Old installers enabled an IPv4-only updater without asking. On a rerun, ask
# for its mode without forcing the user to re-enter mail settings or secrets.
upgrade_duckdns_mode() {
  case ",$(env_get COMPOSE_PROFILES)," in *,duckdns,*) ;; *) return 0 ;; esac
  case "$(env_get DUCKDNS_UPDATE_IP)" in ipv4|ipv6|both) return 0 ;; esac
  warn "This configuration has no valid DuckDNS address-family selection."
  choose_duckdns_mode
  cp .env ".env.backup.$(date +%Y%m%d%H%M%S)"
  env_set DUCKDNS_UPDATE_IP "$DUCKDNS_UPDATE_IP"
}

# --------------------------------------------------------------------------
# Existing .env
# --------------------------------------------------------------------------
# Non-fatal pull: with no internet (or images not yet published) locally
# present images are still usable.
pull_images() {
  # --ignore-pull-failures so one unavailable image (e.g. the GHCR images before
  # they are published) does not abort the pull of the others (mariadb etc.).
  docker compose pull --ignore-pull-failures \
    || warn "Some images could not be downloaded — continuing with what is available."
}

# Secrets carried over from an existing .env on reconfiguration. The database
# volume keeps the old credentials, so generating new ones would break the
# connection between backend and database.
OLD_DB_ROOT_PASSWORD=""; OLD_DB_PASSWORD=""; OLD_JWT_SECRET=""; OLD_GT_VERSION=""
if [ -f .env ]; then
  bold "An existing configuration (.env) was found."
  warn_env_duplicates
  read -r -p "Keep it and just (re)start Grafioschtrader? [Y/n] " keep
  if [ "${keep:-Y}" != "n" ] && [ "${keep:-Y}" != "N" ]; then
    upgrade_duckdns_mode
    randomize_cron
    pull_images
    if $DESKTOP; then verify_desktop_ports; fi
    start_stack
    if $DESKTOP; then desktop_public_base_url; fi
    bold "Grafioschtrader is running with the existing configuration."
    exit 0
  fi
  OLD_DB_ROOT_PASSWORD="$(env_get DB_ROOT_PASSWORD)"
  OLD_DB_PASSWORD="$(env_get DB_PASSWORD)"
  OLD_JWT_SECRET="$(env_get JWT_SECRET)"
  OLD_GT_VERSION="$(env_get GT_VERSION)"
  cp .env ".env.backup.$(date +%Y%m%d%H%M%S)"
  info "The old .env was backed up; database passwords are kept."
fi

# --------------------------------------------------------------------------
# Docker Desktop preflight
# --------------------------------------------------------------------------
# docker-compose.yml fixes the project name, so a second installation folder on the same engine
# would take over the containers and the database volume of the first one.
desktop_preflight() {
  local volumes
  if [ ! -f .env ]; then
    volumes="$(docker volume ls -q --filter label=com.docker.compose.project=grafioschtrader 2>/dev/null | paste -sd' ' -)"
    if [ -n "$volumes" ] || [ -n "$(docker ps -a -q --filter label=com.docker.compose.project=grafioschtrader 2>/dev/null)" ]; then
      fail "Docker Desktop already holds a Grafioschtrader installation (volumes: ${volumes:-none}).
       Run install.sh in the folder of that installation (the one with docker/.env). If that folder is
       lost, remove the installation with 'docker compose -p grafioschtrader down --volumes' only after
       saving what you need, or install afresh elsewhere and load a backup set with restore.sh."
    fi
  fi
  DESKTOP_VERSION="${GT_VERSION:-$OLD_GT_VERSION}"
  [[ "$DESKTOP_VERSION" =~ ^[0-9]+(\.[0-9]+)+$ ]] \
    || fail "a Docker Desktop installation needs a release number. Start the installation with desktop-setup.sh,
       or run: GT_VERSION=<release, e.g. 0.40.7.1> bash install.sh"
  info "Enable 'Start Docker Desktop when you sign in' (Docker Desktop: Settings -> General), so that"
  info "Grafioschtrader starts again with your computer."
}
if $DESKTOP; then desktop_preflight; fi

bold ""
bold "=== Grafioschtrader setup ==="
echo

# --------------------------------------------------------------------------
# Domain / TLS
# --------------------------------------------------------------------------
DOMAIN=""
if ! $DESKTOP; then
  bold "1) Web address"
  info "With a domain, Grafioschtrader gets a free Let's Encrypt HTTPS certificate"
  info "automatically. Without one it runs on plain HTTP in your local network."
  read -r -p "Domain (e.g. myhost.duckdns.org) — leave empty for local HTTP only: " DOMAIN
  DOMAIN="${DOMAIN## }"; DOMAIN="${DOMAIN%% }"
fi

SITE_ADDRESS=":80"
LAN_ADDRESS=""
if [ -n "$DOMAIN" ]; then
  warn "Ports 80 and 443 of this machine must be reachable from the internet"
  warn "(IPv4: NAT port forwarding; IPv6: firewall allowance for this host),"
  warn "otherwise the Let's Encrypt certificate cannot be issued."
  choose_lan_address
  SITE_ADDRESS="${DOMAIN}${LAN_ADDRESS:+, http://${LAN_ADDRESS}}"
fi

# --------------------------------------------------------------------------
# DuckDNS
# --------------------------------------------------------------------------
COMPOSE_PROFILES=""
DUCKDNS_SUBDOMAIN=""
DUCKDNS_TOKEN=""
DUCKDNS_UPDATE_IP=""
use_duckdns="n"
if [ -n "$DOMAIN" ]; then
  case "$DOMAIN" in
    *.duckdns.org)
      info "If your router or another service already keeps ${DOMAIN} pointed at"
      info "your home IP (DDNS client, an existing updater, etc.), answer No —"
      info "you reuse that domain as-is and no second updater is started."
      read -r -p "Run a DuckDNS updater here so ${DOMAIN} points to this host? [Y/n] " a
      [ "${a:-Y}" != "n" ] && [ "${a:-Y}" != "N" ] && use_duckdns="y" ;;
    *) read -r -p "Do you use DuckDNS dynamic DNS for this domain? [y/N] " a
       [ "${a:-n}" = "y" ] || [ "${a:-n}" = "Y" ] && use_duckdns="y" ;;
  esac
fi
if [ "$use_duckdns" = "y" ]; then
  choose_duckdns_mode
  default_sub="${DOMAIN%%.duckdns.org}"
  read -r -p "DuckDNS subdomain [${default_sub}]: " DUCKDNS_SUBDOMAIN
  DUCKDNS_SUBDOMAIN="${DUCKDNS_SUBDOMAIN:-$default_sub}"
  while [ -z "$DUCKDNS_TOKEN" ]; do
    read -r -p "DuckDNS token (from https://www.duckdns.org): " DUCKDNS_TOKEN
  done
  COMPOSE_PROFILES="duckdns"
fi

# --------------------------------------------------------------------------
# Host ports
# --------------------------------------------------------------------------
# The web container publishes these ports on THIS machine. Defaults are 80/443;
# they are changed automatically when something else (another web server, a
# reverse proxy, Home Assistant, ...) already occupies them.
GT_HTTP_PORT=80
GT_HTTPS_PORT=443
if $DESKTOP; then
  # Only the web port is published on Docker Desktop (docker-compose.desktop.yml).
  if port_in_use "$GT_HTTP_PORT"; then
    warn "Port ${GT_HTTP_PORT} is already in use on this computer."
    GT_HTTP_PORT="$(ask_free_port "Port for Grafioschtrader in the browser" 8080 0)"
  fi
elif [ -n "$DOMAIN" ]; then
  if port_in_use 80 || port_in_use 443; then
    echo
    warn "Ports 80 and/or 443 are already in use on this machine."
    warn "Automatic HTTPS for a public domain requires Grafioschtrader to own"
    warn "both 80 and 443 (Let's Encrypt validates on those ports), so the other"
    warn "service must be stopped first. Alternatively re-run without a domain to"
    warn "run Grafioschtrader on different ports (local HTTP, no certificate)."
    read -r -p "Continue and let Grafioschtrader claim 80/443 anyway? [y/N] " c
    { [ "${c:-N}" = "y" ] || [ "${c:-N}" = "Y" ]; } \
      || fail "Aborted. Free ports 80/443, or re-run without a domain for alternative ports."
  fi
else
  if port_in_use "$GT_HTTP_PORT"; then
    echo
    warn "Port ${GT_HTTP_PORT} is already in use on this machine."
    GT_HTTP_PORT="$(ask_free_port "Host HTTP port to publish Grafioschtrader on" 8080 "$GT_HTTPS_PORT")"
  fi
  # In local mode Caddy serves HTTP only, but compose still needs a free host
  # port to map container 443 onto — pick an alternative if 443 is taken.
  if port_in_use "$GT_HTTPS_PORT"; then
    GT_HTTPS_PORT="$(ask_free_port "Host HTTPS port (unused in local mode, must just be free)" 8443 "$GT_HTTP_PORT")"
  fi
fi

# --------------------------------------------------------------------------
# Admin email
# --------------------------------------------------------------------------
echo
bold "2) Administrator"
info "The user who registers with this email address receives admin rights."
ADMIN_EMAIL=""
while [ -z "$ADMIN_EMAIL" ]; do
  read -r -p "Admin email address: " ADMIN_EMAIL
done

# --------------------------------------------------------------------------
# SMTP
# --------------------------------------------------------------------------
echo
MAIL_HOST=""; MAIL_PORT="465"; MAIL_USER=""; MAIL_PASSWORD=""
MAIL_SMTP_AUTH="true"; MAIL_SMTP_SSL="true"; MAIL_SMTP_STARTTLS="false"
GT_MAILPIT_PORT=""
smtp=Y
if $DESKTOP; then
  bold "3) Emails"
  info "Grafioschtrader sends emails for the registration, a password reset and alarms."
  info "Where should they go?"
  info "  1) A local mailbox on this computer, opened in the browser (Mailpit, no mail account needed)"
  info "  2) Your mail provider's server (SMTP), so that they reach your normal inbox"
  while true; do
    read -r -p "Keep mail in a local mailbox (1) or send it through an SMTP server (2)? [default 1]: " m
    case "${m:-1}" in 1) smtp=local; break ;; 2) smtp=Y; break ;; *) warn "Choose 1 or 2." ;; esac
  done
else
  bold "3) Outgoing mail (SMTP)"
  info "Registration sends a confirmation email. Without SMTP, new users cannot"
  info "complete their registration."
  read -r -p "Configure SMTP now? [Y/n] " smtp
fi
if [ "$smtp" = local ]; then
  MAIL_HOST=mailpit; MAIL_PORT=1025; MAIL_USER=grafioschtrader@localhost.invalid; MAIL_PASSWORD=""
  MAIL_SMTP_AUTH=false; MAIL_SMTP_SSL=false; MAIL_SMTP_STARTTLS=false
  GT_MAILPIT_PORT=8025
  if port_in_use "$GT_MAILPIT_PORT" || [ "$GT_MAILPIT_PORT" = "$GT_HTTP_PORT" ]; then
    warn "Port ${GT_MAILPIT_PORT} is already in use on this computer."
    GT_MAILPIT_PORT="$(ask_free_port "Port for the local mailbox in the browser" 8026 "$GT_HTTP_PORT")"
  fi
  COMPOSE_PROFILES=mailpit
  info "Every user of this computer can open the mailbox; it holds password-reset mails too."
elif [ "${smtp:-Y}" != "n" ] && [ "${smtp:-Y}" != "N" ]; then
  read -r -p "SMTP host (e.g. smtp.gmail.com): " MAIL_HOST
  read -r -p "SMTP port [465]: " MAIL_PORT
  MAIL_PORT="${MAIL_PORT:-465}"
  read -r -p "SMTP username (usually the sender email): " MAIL_USER
  read -r -s -p "SMTP password: " MAIL_PASSWORD; echo
  if [ "$MAIL_PORT" = "587" ]; then
    MAIL_SMTP_SSL="false"; MAIL_SMTP_STARTTLS="true"
  fi
else
  warn "Skipping SMTP — user registration emails will NOT work until you set"
  warn "the MAIL_* values in .env and run 'docker compose up -d' again."
fi

# --------------------------------------------------------------------------
# Users
# --------------------------------------------------------------------------
echo
bold "4) Users"
users_default=20
if $DESKTOP; then
  users_default=1
  info "The first account that confirms its registration takes a place."
fi
read -r -p "Maximum number of users [${users_default}]: " GT_ALLOWED_USERS
GT_ALLOWED_USERS="${GT_ALLOWED_USERS:-$users_default}"

# --------------------------------------------------------------------------
# Secrets + sizing
# --------------------------------------------------------------------------
DB_ROOT_PASSWORD="${OLD_DB_ROOT_PASSWORD:-$(gen_secret 24)}"
DB_PASSWORD="${OLD_DB_PASSWORD:-$(gen_secret 24)}"
JWT_SECRET="${OLD_JWT_SECRET:-$(gen_secret 48)}"

# The memory the engine gives the containers: the host memory on Linux, the limit of the
# virtual machine on Docker Desktop.
mem_mb="$(container_memory_mb)"
if [ "$mem_mb" -lt 3000 ]; then
  JAVA_OPTS="-Xms128m -Xmx896m";  DB_POOL="384M"
elif [ "$mem_mb" -lt 6000 ]; then
  JAVA_OPTS="-Xms256m -Xmx1792m"; DB_POOL="1G"
else
  JAVA_OPTS="-Xms512m -Xmx2048m"; DB_POOL="2G"
fi
info "Detected ~${mem_mb} MB memory for the containers -> Java heap '${JAVA_OPTS}', DB buffer pool ${DB_POOL}"
if $DESKTOP && [ "$mem_mb" -lt 3000 ]; then
  warn "Docker Desktop gives the containers less than 3 GB of memory; Grafioschtrader runs slowly with that."
  case "$(uname -s)" in
    Darwin) warn "Raise it in Docker Desktop: Settings -> Resources -> Memory." ;;
    *) warn "With the WSL 2 backend set memory= in section [wsl2] of %UserProfile%\\.wslconfig. The limit"
       warn "applies to every WSL distribution of your user, not only to Docker, and takes effect after"
       warn "'wsl --shutdown'." ;;
  esac
fi

# --------------------------------------------------------------------------
# Write .env
# --------------------------------------------------------------------------
# Disabling a Compose profile does not stop its already-running containers.
if $DESKTOP; then
  if [ -f .env ]; then stop_dropped_mailpit "$COMPOSE_PROFILES"; fi
elif [ "$use_duckdns" != y ] && [ -f .env ]; then
  docker compose --profile duckdns stop duckdns
fi
umask 077
# Every value goes through env_quote: Compose would alter an SMTP password with '$', '#', a space
# or a quote in an unquoted value.
env_line() { printf '%s=%s\n' "$1" "$(env_quote "$2")"; }
{
  printf '# Generated by install.sh on %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf '# You can edit this file and apply changes with: docker compose up -d\n\n'
  env_line DB_ROOT_PASSWORD "$DB_ROOT_PASSWORD"
  env_line DB_PASSWORD "$DB_PASSWORD"
  env_line JWT_SECRET "$JWT_SECRET"
  echo
  env_line ADMIN_EMAIL "$ADMIN_EMAIL"
  env_line GT_ALLOWED_USERS "$GT_ALLOWED_USERS"
  echo
  env_line GT_SITE_ADDRESS "$SITE_ADDRESS"
  env_line GT_HTTP_PORT "$GT_HTTP_PORT"
  env_line GT_HTTPS_PORT "$GT_HTTPS_PORT"
  echo
  if [ -n "$COMPOSE_PROFILES" ]; then env_line COMPOSE_PROFILES "$COMPOSE_PROFILES"; else echo; fi
  env_line DUCKDNS_SUBDOMAIN "$DUCKDNS_SUBDOMAIN"
  env_line DUCKDNS_TOKEN "$DUCKDNS_TOKEN"
  env_line DUCKDNS_UPDATE_IP "$DUCKDNS_UPDATE_IP"
  echo
  env_line MAIL_HOST "$MAIL_HOST"
  env_line MAIL_PORT "$MAIL_PORT"
  env_line MAIL_USER "$MAIL_USER"
  env_line MAIL_PASSWORD "$MAIL_PASSWORD"
  env_line MAIL_SMTP_AUTH "$MAIL_SMTP_AUTH"
  env_line MAIL_SMTP_SSL "$MAIL_SMTP_SSL"
  env_line MAIL_SMTP_STARTTLS "$MAIL_SMTP_STARTTLS"
  echo
  env_line JAVA_OPTS "$JAVA_OPTS"
  env_line DB_INNODB_BUFFER_POOL_SIZE "$DB_POOL"
  echo
  if $DESKTOP; then
    env_line GT_VERSION "$DESKTOP_VERSION"
    echo
    printf '# Docker Desktop: local-only installation, see docker-compose.desktop.yml\n'
    env_line GT_PLATFORM desktop
    env_line COMPOSE_FILE docker-compose.yml:docker-compose.desktop.yml
    env_line COMPOSE_PATH_SEPARATOR :
    env_line GT_CONTAINER_IPV6 off
    [ -z "$GT_MAILPIT_PORT" ] || env_line GT_MAILPIT_PORT "$GT_MAILPIT_PORT"
  else
    env_line GT_VERSION latest
  fi
} > .env
info "Configuration written to .env (file permissions restricted to your user)."

# --------------------------------------------------------------------------
# Start
# --------------------------------------------------------------------------
echo
bold "Daily download schedule"
randomize_cron

echo
bold "Downloading images and starting Grafioschtrader ..."
pull_images

# The prebuilt GHCR images may not be published yet (or may be private), in
# which case the pull above failed with "denied" and 'up' would fail too.
# Detect any image the stack needs that is neither present locally nor
# pullable, and offer to build it from source instead of failing cryptically.
missing=""
for img in $(docker compose config --images 2>/dev/null | sort -u); do
  docker image inspect "$img" >/dev/null 2>&1 || missing="${missing} ${img}"
done
if [ -n "$missing" ] && $DESKTOP; then
  fail "The images of V${DESKTOP_VERSION} are not published yet. Run the setup again in about 30 minutes."
elif [ -n "$missing" ]; then
  warn "These images are not available locally and could not be downloaded:"
  for img in $missing; do warn "    ${img}"; done
  info "The prebuilt images may not be published yet, or their GHCR packages are"
  info "still private. You can build them locally from source instead (the Angular"
  info "build needs roughly 4 GB of free RAM and is slow on a Raspberry Pi)."
  read -r -p "Build the images locally now? [y/N] " b
  if [ "${b:-N}" = "y" ] || [ "${b:-N}" = "Y" ]; then
    docker compose -f docker-compose.yml -f docker-compose.build.yml build
    start_stack -f docker-compose.yml -f docker-compose.build.yml
  else
    fail "Cannot start without the images. Re-run install.sh once they are published/public, or build locally."
  fi
else
  if $DESKTOP; then verify_desktop_ports; fi
  start_stack
  if $DESKTOP; then desktop_public_base_url; fi
fi

echo
port_suffix=""; [ "$GT_HTTP_PORT" != "80" ] && port_suffix=":${GT_HTTP_PORT}"
if $DESKTOP; then
  launcher_kind=".cmd files"; launchers="update.cmd, backup.cmd, restore.cmd and uninstall.cmd"
  if [ "$(uname -s)" = Darwin ]; then
    launcher_kind=".command files"; launchers="Update.command, Backup.command, Restore.command and Uninstall.command"
  fi
  bold "=== Done! ==="
  info "Open:  http://localhost${port_suffix}/grafioschtrader/"
  [ -z "$GT_MAILPIT_PORT" ] || info "Mailbox:  http://localhost:${GT_MAILPIT_PORT}/"
  echo
  info "Register first with ${ADMIN_EMAIL}: this installation allows ${GT_ALLOWED_USERS} user(s), and the"
  info "first confirmed account takes a place. That account receives admin rights."
  [ -z "$GT_MAILPIT_PORT" ] || info "The confirmation mail arrives in the mailbox above."
  echo
  info "Your data lives inside Docker Desktop. 'Reset to factory defaults', 'Clean / Purge data' and"
  info "uninstalling Docker Desktop delete it. Backups are written to"
  info "    $(mkdir -p backups && display_path backups)"
  info "on this computer and survive that, but not the loss of the computer. Copy them elsewhere."
  info "In $(display_path .) the ${launcher_kind}"
  info "    ${launchers}"
  info "update, back up, restore and remove the installation with a double click."
  echo
  info "Grafioschtrader is built for a computer that runs around the clock: prices and bookings are brought"
  info "up to date only while this computer is awake. For permanent use, a Raspberry Pi or another small"
  info "Linux host is recommended."
  exit 0
fi
if [ -n "$DOMAIN" ]; then
  URL="https://${DOMAIN}/grafioschtrader/"
else
  host_ip="$(hostname -I 2>/dev/null | awk '{print $1}' || true)"
  URL="http://${host_ip:-localhost}${port_suffix}/grafioschtrader/"
fi
bold "=== Done! ==="
info "The backend and database healthchecks passed. View logs with:"
info "    docker compose logs -f backend"
echo
info "Then open:  ${URL}"
[ -z "$LAN_ADDRESS" ] || info "In the local network also:  http://${LAN_ADDRESS}/grafioschtrader/"
info "Register with ${ADMIN_EMAIL} — this first account receives admin rights."
