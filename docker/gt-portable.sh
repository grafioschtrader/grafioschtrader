# shellcheck shell=bash
#
# Portable helpers of the Docker scripts. Sourced by install.sh, update.sh, uninstall.sh, backup.sh
# and restore.sh (and by the test scripts); not meant to be run on its own. It contains functions
# only.
#
# The scripts run on Linux with GNU tools, on macOS with the system /bin/bash 3.2 and the BSD
# tools, and on Windows in Git Bash. Each function here replaces a construct that fails on one
# of them or gives a wrong answer there without failing: grep -P, sed -i, sha256sum, timeout,
# sort -V, tar --wildcards, chmod --reference, ss / netstat -tln and /proc/meminfo.
#
# Rules for every script that sources this file: expand an array as ${a[@]+"${a[@]}"} unless a
# length check guards it, and use no bash-4 feature (declare -A, mapfile, ${v,,}, negative
# indices).

# --------------------------------------------------------------------------
# .env
# --------------------------------------------------------------------------
# Compose interpolates '$' in unquoted and double-quoted values and ends an unquoted value at
# ' #'. A value is therefore written bare only when it consists of harmless characters, else in
# single quotes (literal for Compose), and only a value that contains a single quote itself in
# double quotes with \ " and $ escaped.

# Prints VALUE in the quoting Compose reads back as exactly VALUE.
env_quote() {
  local value="$1"
  case "$value" in
    *[![:alnum:]_./:@,+-]*) ;;
    *) printf '%s' "$value"; return 0 ;;
  esac
  case "$value" in
    *\'*) printf '"%s"' "$(printf '%s' "$value" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g' -e 's/\$/$$/g')" ;;
    *) printf "'%s'" "$value" ;;
  esac
}

# Reverses env_quote for a raw value as it stands after the '=' of a .env line.
env_unquote() {
  local raw="$1" inner out="" i char next
  case "$raw" in
    \'*\')
      [ "${#raw}" -ge 2 ] || { printf '%s' "$raw"; return 0; }
      inner="${raw#\'}"; printf '%s' "${inner%\'}" ;;
    \"*\")
      [ "${#raw}" -ge 2 ] || { printf '%s' "$raw"; return 0; }
      inner="${raw#\"}"; inner="${inner%\"}"
      i=0
      while [ "$i" -lt "${#inner}" ]; do
        char="${inner:$i:1}"; next="${inner:$((i + 1)):1}"
        if [ "$char" = '\' ] && { [ "$next" = '\' ] || [ "$next" = '"' ]; }; then
          out="$out$next"; i=$((i + 2))
        elif [ "$char" = '$' ] && [ "$next" = '$' ]; then
          out="$out\$"; i=$((i + 2))
        else
          out="$out$char"; i=$((i + 1))
        fi
      done
      printf '%s' "$out" ;;
    *)
      # Unquoted, as Compose reads it: ' #' starts a comment, trailing blanks are dropped. A '$'
      # stays as written, although Compose interpolates it there; env_quote never writes that.
      raw="${raw%%[[:blank:]]#*}"
      while [ "${raw%[[:blank:]]}" != "$raw" ]; do raw="${raw%[[:blank:]]}"; done
      printf '%s' "$raw" ;;
  esac
}

# Value of KEY in FILE (default .env): the last definition, which is the one Compose uses,
# without a trailing carriage return and with its quoting removed. Empty when the key is absent.
env_get() {
  local key="$1" file="${2:-.env}" raw
  [ -f "$file" ] || return 0
  raw="$(GT_ENV_KEY="$key" awk '
    BEGIN { k = ENVIRON["GT_ENV_KEY"] "=" }
    index($0, k) == 1 { v = substr($0, length(k) + 1) }
    END { if (v != "") print v }' "$file")"
  raw="${raw%$'\r'}"
  env_unquote "$raw"
}

# Sets KEY to VALUE in FILE (default .env). The first definition is replaced in place, every
# later one is removed; without a definition the line is appended. The new content goes into a
# temporary file beside FILE (created with mode 0600), which then replaces FILE, so an
# interruption leaves the old file intact. All other lines stay byte for byte.
env_set() {
  local key="$1" value="$2" file="${3:-.env}" dir tmp line
  dir="$(dirname "$file")"
  tmp="$(mktemp "$dir/.env.XXXXXX")" || return 1
  chmod 600 "$tmp" 2>/dev/null || true
  line="$key=$(env_quote "$value")"
  # A read loop rather than awk: the awk of Git Bash drops the carriage return of CRLF lines.
  {
    local current done=false
    if [ -f "$file" ]; then
      while IFS= read -r current || [ -n "$current" ]; do
        case "$current" in
          "$key="*) $done || printf '%s\n' "$line"; done=true ;;
          *) printf '%s\n' "$current" ;;
        esac
      done < "$file"
    fi
    $done || printf '%s\n' "$line"
  } > "$tmp" || { rm -f "$tmp"; return 1; }
  mv -f "$tmp" "$file"
}

# Keys defined more than once in FILE (default .env), one per line. Compose uses the last one.
env_check_duplicates() {
  local file="${1:-.env}"
  [ -f "$file" ] || return 0
  sed -n 's/^\([A-Za-z_][A-Za-z0-9_]*\)=.*/\1/p' "$file" | sort | uniq -d
}

# Prints a warning for every key defined more than once in .env. Needs warn() of the caller.
warn_env_duplicates() {
  local key
  for key in $(env_check_duplicates "${1:-.env}"); do
    warn "$key is defined more than once in .env; the last definition counts."
  done
}

# --------------------------------------------------------------------------
# Files and archives
# --------------------------------------------------------------------------
# SHA-256 of standard input, as a bare hex string.
stream_sha256() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum | cut -d' ' -f1
  else
    shasum -a 256 | cut -d' ' -f1
  fi
}

# SHA-256 of FILE, as a bare hex string.
file_sha256() {
  stream_sha256 < "$1"
}

# Release numbers have three or four parts (0.40.5, 0.40.5.1); sort -V is missing on older macOS.
version_sort() {
  sort -t. -k1,1n -k2,2n -k3,3n -k4,4n
}

# Gives DST the mode of SRC as far as a delivered file needs it: executable or not.
copy_mode() {
  if [ -x "$1" ]; then chmod 755 "$2"; else chmod 644 "$2"; fi
}

# Extracts the members matching the shell patterns from the gzipped tar archive ARCHIVE ('-' for
# standard input) into DIR, dropping the top directory of the archive. GNU tar needs --wildcards
# for patterns; bsdtar on macOS matches patterns by default and rejects the option.
tar_extract_members() {
  local archive="$1" dir="$2"
  local -a wildcards=()
  shift 2
  if tar --version 2>/dev/null | grep 'GNU tar' >/dev/null; then wildcards=(--wildcards); fi
  tar -xzf "$archive" -C "$dir" --strip-components=1 ${wildcards[@]+"${wildcards[@]}"} "$@"
}

# --------------------------------------------------------------------------
# Processes
# --------------------------------------------------------------------------
# Runs CMD with a time limit of SECONDS and returns its exit status, 124 when the limit expired.
with_timeout() {
  local seconds="$1"
  shift
  if command -v timeout >/dev/null 2>&1; then
    timeout "$seconds" "$@"
  else
    watchdog_timeout "$seconds" "$@"
  fi
}

# with_timeout for a system without timeout(1), such as macOS: the command runs in the
# background, a watchdog sends TERM after SECONDS and KILL five seconds later. A command that
# ended by a signal once the limit had passed counts as expired. The watchdog has no standard
# output, so it never holds open the pipe of a command substitution.
watchdog_timeout() {
  local seconds="$1" pid watchdog status=0 start
  shift
  start="$(date +%s)"
  "$@" &
  pid=$!
  (
    sleep "$seconds"
    kill -TERM "$pid" 2>/dev/null && { sleep 5; kill -KILL "$pid" 2>/dev/null; }
  ) >/dev/null 2>&1 &
  watchdog=$!
  wait "$pid" 2>/dev/null || status=$?
  kill "$watchdog" 2>/dev/null || true
  wait "$watchdog" 2>/dev/null || true
  if [ "$status" -gt 128 ] && [ $(( $(date +%s) - start )) -ge "$seconds" ]; then
    return 124
  fi
  return "$status"
}

# --------------------------------------------------------------------------
# Host
# --------------------------------------------------------------------------
# True if a TCP port already has a listener on this machine. Best-effort: when no tool can tell,
# the port is assumed free. In Git Bash, netstat is the Windows netstat.exe, whose state column
# is translated (a German system prints ABHÖREN); a listening socket is recognized by its remote
# address 0.0.0.0:0 or [::]:0 instead.
# grep reads the whole netstat output: grep -q would stop at the first match, netstat would then die
# of SIGPIPE on a long connection list, and pipefail would report a taken port as free.
port_in_use() {
  case "$(uname -s)" in
    Darwin)
      lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1 ;;
    MINGW*|MSYS*|CYGWIN*)
      netstat -ano -p TCP 2>/dev/null | grep -E "[:.]$1[[:space:]]+([0-9.]+|\[[^]]*\]):0[[:space:]]" >/dev/null ;;
    *)
      if command -v ss >/dev/null 2>&1; then
        [ -n "$(ss -Htln "sport = :$1" 2>/dev/null)" ]
      elif command -v netstat >/dev/null 2>&1; then
        netstat -tln 2>/dev/null | grep -E "[:.]$1[[:space:]]" >/dev/null
      else
        return 1
      fi ;;
  esac
}

# Memory in MB that the containers may use: what the engine reports, which on Docker Desktop is
# the limit of its virtual machine rather than the RAM of the computer. Falls back to
# /proc/meminfo and finally to 4096.
container_memory_mb() {
  local bytes mem_mb=0
  bytes="$(docker info --format '{{.MemTotal}}' 2>/dev/null || true)"
  case "$bytes" in
    ''|*[!0-9]*) ;;
    *) mem_mb=$(( bytes / 1024 / 1024 )) ;;
  esac
  if [ "$mem_mb" -le 0 ] && [ -r /proc/meminfo ]; then
    mem_mb="$(awk '/MemTotal/ { print int($2 / 1024) }' /proc/meminfo)"
  fi
  case "$mem_mb" in ''|*[!0-9]*|0) mem_mb=4096 ;; esac
  printf '%s\n' "$mem_mb"
}

# --------------------------------------------------------------------------
# Docker Desktop
# --------------------------------------------------------------------------
# True when this installation runs on Docker Desktop (GT_PLATFORM=desktop in .env). A missing key
# means a server installation, so every installation made before desktop support keeps its path.
is_desktop() {
  [ "$(env_get GT_PLATFORM)" = desktop ]
}

# Stops with a message naming the active Docker context when the engine the CLI talks to cannot be
# the one of this desktop installation: Windows containers, a remote engine or one selected
# through DOCKER_HOST / DOCKER_CONTEXT, a Compose without --wait-timeout, or (unless MODE is
# install) an engine that does not hold this installation. Needs fail() of the caller.
desktop_engine_check() {
  local mode="${1:-}" context endpoint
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
      # The default context of Docker Desktop reaches the same engine through the system path.
      [ "$(docker info --format '{{.OperatingSystem}}' 2>/dev/null)" = "Docker Desktop" ] \
        || fail "Docker context '$context' ($endpoint) is not Docker Desktop. Select it with
       'docker context use desktop-linux' and try again." ;;
    *) fail "Docker context '$context' points to ${endpoint:-an unknown engine}, not to Docker Desktop on this
       computer. Select it with 'docker context use desktop-linux' (and unset DOCKER_HOST) and try again." ;;
  esac
  docker compose up --help 2>/dev/null | grep -- '--wait-timeout' >/dev/null \
    || fail "this Docker Compose is too old (no 'up --wait-timeout'). Update Docker Desktop and try again."
  if [ "$mode" != install ]; then
    docker compose ps -a --format '{{.Service}}' 2>/dev/null | grep -x mariadb >/dev/null \
      || fail "the engine of Docker context '$context' holds no Grafioschtrader database. If Docker Desktop
       was reset, install afresh and load a backup set with restore.sh."
  fi
}

# --------------------------------------------------------------------------
# Containers and backup sets
# --------------------------------------------------------------------------
# 'docker compose exec -T' forwards standard input to the container. Every call that needs no input
# reads /dev/null, or it would swallow the answers a script still has to read.
# Waits until SERVICE reports the health status healthy, at most SECONDS (default 150).
wait_healthy() {
  local service="$1" seconds="${2:-150}" deadline id status
  deadline=$(( $(date +%s) + seconds ))
  while :; do
    id="$(docker compose ps -q "$service" 2>/dev/null || true)"
    status=unknown
    [ -z "$id" ] || status="$(docker inspect -f '{{.State.Health.Status}}' "$id" 2>/dev/null || echo unknown)"
    [ "$status" = healthy ] && return 0
    [ "$(date +%s)" -lt "$deadline" ] || return 1
    sleep 5
  done
}

# Image tag of the backend container this installation runs (also a stopped one), else GT_VERSION
# from .env, else 'unknown'.
backend_image_tag() {
  local id image
  id="$(docker compose ps -a -q backend 2>/dev/null | head -n 1 || true)"
  image=""
  [ -z "$id" ] || image="$(docker inspect -f '{{.Config.Image}}' "$id" 2>/dev/null || true)"
  case "$image" in
    *:*) printf '%s\n' "${image##*:}" ;;
    *) image="$(env_get GT_VERSION)"; printf '%s\n' "${image:-unknown}" ;;
  esac
}

# Highest successfully applied Flyway version of the database; empty when it cannot be read. The
# mariadb service must be running.
schema_version() {
  local db
  db="$(env_get DB_NAME)"
  docker compose exec -T mariadb mariadb -uroot -p"$(env_get DB_ROOT_PASSWORD)" -N -B "${db:-grafioschtrader}" \
    -e 'select version from flyway_schema_history where success = 1 order by installed_rank desc limit 1' \
    < /dev/null 2>/dev/null | tr -d '\r' || true
}

# Writes a backup set backups/KIND-YYYY-MM-DD-HHMMSS: the verified database dump, .env, config/ and
# VERSION (image tag of the backend and highest Flyway version). The set is assembled in a
# backups/.incomplete-* directory with restricted access and renamed only when it is complete, so
# an interrupted run never leaves a set that looks valid. Sets GT_BACKUP_SET to the path of the
# new set. Needs info() and fail() of the caller.
gt_backup_set() {
  local kind="$1" root_pw db old_umask tmp name final n=2 tables
  root_pw="$(env_get DB_ROOT_PASSWORD)"
  db="$(env_get DB_NAME)"; db="${db:-grafioschtrader}"
  [ -n "$root_pw" ] || fail "DB_ROOT_PASSWORD is missing from .env."
  old_umask="$(umask)"
  umask 077
  mkdir -p backups
  find backups -maxdepth 1 -type d -name '.incomplete-*' -mtime +0 -exec rm -rf {} + 2>/dev/null || true
  tmp="$(mktemp -d backups/.incomplete-XXXXXX)" || fail "cannot create a directory under backups/."
  docker compose up -d mariadb >/dev/null || fail "could not start the database container."
  wait_healthy mariadb 150 || fail "the database did not become healthy — no backup was written."
  docker compose exec -T mariadb \
    mariadb-dump -uroot -p"$root_pw" --single-transaction --routines --events "$db" < /dev/null \
    | gzip > "$tmp/database.sql.gz" \
    || fail "the database dump failed — nothing was changed. The partial files are in $tmp."
  gzip -t "$tmp/database.sql.gz" 2>/dev/null || fail "the database dump is not readable — nothing was changed."
  tables="$(gzip -dc "$tmp/database.sql.gz" | grep -c '^CREATE TABLE' || true)"
  [ "${tables:-0}" -gt 0 ] || fail "the database dump contains no tables — nothing was changed."
  cp -p .env "$tmp/env"
  if [ -d config ]; then cp -Rp config "$tmp/config"; else mkdir "$tmp/config"; fi
  printf 'image=%s\nschema=%s\n' "$(backend_image_tag)" "$(schema_version)" > "$tmp/VERSION"
  name="$kind-$(date +%Y-%m-%d-%H%M%S)"
  final="backups/$name"
  while [ -e "$final" ]; do final="backups/$name-$n"; n=$((n + 1)); done
  mv "$tmp" "$final" || fail "cannot rename $tmp to $final."
  umask "$old_umask"
  # shellcheck disable=SC2034  # read by the scripts that call this function
  GT_BACKUP_SET="$final"
  info "Backup set $final ($(du -sh "$final" | cut -f1), $tables tables)"
}

# Points the global parameter g.public.base.url at http://localhost[:GT_HTTP_PORT], which the
# password-reset link and passkeys need. A value with another host was set by the person and stays.
# Prints the number of changed rows (0 or 1). The mariadb service must be running; a running backend
# keeps the old value in its cache until it is restarted.
apply_public_base_url() {
  local port url db
  port="$(env_get GT_HTTP_PORT)"; port="${port:-80}"
  url="http://localhost"
  [ "$port" = 80 ] || url="$url:$port"
  db="$(env_get DB_NAME)"
  docker compose exec -T mariadb mariadb -uroot -p"$(env_get DB_ROOT_PASSWORD)" -N -B "${db:-grafioschtrader}" \
    -e "UPDATE globalparameters SET property_string = '$url' WHERE property_name = 'g.public.base.url'
          AND (property_string IS NULL OR property_string = 'none' OR property_string LIKE 'http://localhost%');
        SELECT ROW_COUNT();" < /dev/null | tr -d '\r'
}

# Absolute path of DIR for messages, in the C:/... form on Windows.
display_path() {
  (cd "$1" && { pwd -W 2>/dev/null || pwd; })
}
