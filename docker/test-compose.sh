#!/usr/bin/env bash
# Renders the real docker-compose.yml with the real Compose binary and a synthetic .env, without
# starting anything. Catches what the stubbed tests let through: undeclared networks or volumes,
# wrong published ports and .env values that Compose reads differently from env_get. Needs
# docker compose and jq; run by the Linux job of .github/workflows/docker-scripts.yml.
set -euo pipefail
docker_dir="$(cd "$(dirname "$0")" && pwd)"
# shellcheck source=gt-portable.sh
. "$docker_dir/gt-portable.sh"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cp "$docker_dir/docker-compose.yml" "$work/"
cd "$work"

fail() { printf 'FAIL: %s\n' "$*" >&2; exit 1; }
render() { docker compose config --format json > "$work/config.json" || fail 'docker compose config failed'; }
query() { jq -r "$1" "$work/config.json"; }
expect() { [ "$(query "$1")" = "$2" ] || fail "$1 is '$(query "$1")', expected '$2'"; }
# docker compose config writes a literal '$' as '$$' so that its output can be read again; the
# container receives a single '$'.
expect_env() {
  local actual
  actual="$(query "$1 | gsub(\"[$][$]\"; \"$\")")"
  [ "$actual" = "$2" ] || fail "$1 is '$actual', expected '$2'"
}

# Values with a space, '$', '#', both quote characters and a backslash: one of them takes the
# single-quoted form of env_quote, the other the double-quoted one.
SINGLE='pa ss$word #1 "x"'
DOUBLE="it's \$HOME #2 \"q\" back\\slash"
env_set DB_ROOT_PASSWORD 'root-secret'
env_set DB_PASSWORD "$DOUBLE"
env_set JWT_SECRET 'jwt-secret-of-at-least-thirty-two-chars'
env_set ADMIN_EMAIL 'admin@example.org'
env_set GT_SITE_ADDRESS 'example.org, http://192.168.1.10'
env_set GT_HTTP_PORT 8080
env_set GT_HTTPS_PORT 8443
env_set MAIL_PASSWORD "$SINGLE"
env_set JAVA_OPTS '-Xms512m -Xmx2048m'
env_set GT_VERSION 0.40.7.1
grep -q "^MAIL_PASSWORD='" .env || fail 'MAIL_PASSWORD did not take the single-quoted form'
grep -q '^DB_PASSWORD="' .env || fail 'DB_PASSWORD did not take the double-quoted form'

render
expect '.services | keys | join(" ")' 'backend mariadb web'
expect '.networks | keys | join(" ")' 'default proxy'
expect '.volumes | keys | join(" ")' 'caddy_config caddy_data db_data'
expect '.services.web.ports | length' 3
expect '[.services.web.ports[].published] | join(" ")' '8080 8443 8443'
expect '[.services.web.ports[] | .host_ip // ""] | join("")' ''
expect '.services.backend.image' 'ghcr.io/grafioschtrader/grafioschtrader-backend:0.40.7.1'
# What Compose hands to the containers equals what the scripts read with env_get.
expect_env '.services.backend.environment.SPRING_MAIL_PASSWORD' "$(env_get MAIL_PASSWORD)"
expect_env '.services.backend.environment.SPRING_DATASOURCE_PASSWORD' "$(env_get DB_PASSWORD)"
expect_env '.services.mariadb.environment.MARIADB_PASSWORD' "$DOUBLE"
expect_env '.services.backend.environment.SPRING_MAIL_PASSWORD' "$SINGLE"
expect '.services.backend.environment.JAVA_OPTS' '-Xms512m -Xmx2048m'
expect '.services.web.environment.GT_SITE_ADDRESS' 'example.org, http://192.168.1.10'

env_set COMPOSE_PROFILES duckdns
env_set DUCKDNS_UPDATE_IP ipv6
render
expect '.services | keys | join(" ")' 'backend duckdns mariadb web'
expect '.services.duckdns.environment.UPDATE_IP' 'ipv6'
[ -z "$(env_check_duplicates)" ] || fail "duplicate keys in the synthetic .env: $(env_check_duplicates)"

# Docker Desktop: the overlay from .env, without -f, leaves one web port on 127.0.0.1 and adds the
# mailbox with its volume only under its profile.
cp "$docker_dir/docker-compose.desktop.yml" "$work/"
env_set COMPOSE_PROFILES ''
env_set DUCKDNS_UPDATE_IP ''
env_set GT_PLATFORM desktop
env_set COMPOSE_FILE docker-compose.yml:docker-compose.desktop.yml
env_set COMPOSE_PATH_SEPARATOR :
render
expect '.services | keys | join(" ")' 'backend mariadb web'
expect '.volumes | keys | join(" ")' 'caddy_config caddy_data db_data'
expect '.services.web.ports | length' 1
expect '.services.web.ports[0].host_ip' '127.0.0.1'
expect '.services.web.ports[0].published' '8080'
expect '.services.web.ports[0].target' '80'
env_set COMPOSE_PROFILES mailpit
env_set GT_MAILPIT_PORT 8026
render
expect '.services | keys | join(" ")' 'backend mailpit mariadb web'
expect '.volumes | keys | join(" ")' 'caddy_config caddy_data db_data mailpit_data'
expect '[.services[].ports // [] | .[]] | length' 2
expect '[.services[].ports // [] | .[] | .host_ip] | unique | join(" ")' '127.0.0.1'
expect '.services.mailpit.ports[0].published' '8026'
expect '.services.mailpit.ports[0].target' '8025'
expect '.services.mailpit.volumes[0].source' 'mailpit_data'

printf 'PASS: services, networks, volumes, published ports and .env values as Compose renders them,\n'
printf '      for a server and for Docker Desktop with and without the local mailbox\n'
