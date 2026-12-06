# shellcheck shell=bash
#
# Portable helpers of the Docker scripts. Sourced by install.sh and update.sh (and by the
# test scripts); not meant to be run on its own. It contains functions only.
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
  if tar --version 2>/dev/null | grep -q 'GNU tar'; then wildcards=(--wildcards); fi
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
port_in_use() {
  case "$(uname -s)" in
    Darwin)
      lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1 ;;
    MINGW*|MSYS*|CYGWIN*)
      netstat -ano -p TCP 2>/dev/null | grep -qE "[:.]$1[[:space:]]+([0-9.]+|\[[^]]*\]):0[[:space:]]" ;;
    *)
      if command -v ss >/dev/null 2>&1; then
        [ -n "$(ss -Htln "sport = :$1" 2>/dev/null)" ]
      elif command -v netstat >/dev/null 2>&1; then
        netstat -tln 2>/dev/null | grep -qE "[:.]$1[[:space:]]"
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
