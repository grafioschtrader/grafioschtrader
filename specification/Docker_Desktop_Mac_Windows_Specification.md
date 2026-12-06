# Grafioschtrader on macOS and Windows with Docker Desktop — Specification

**Code baseline:** backend 0.40.5.1, highest Flyway script `V0_40_6__task_daily_claim.sql`.

A person with a Mac or a Windows PC can run their own Grafioschtrader instance with Docker Desktop. They do not
need a Linux host, a Linux shell session or Linux knowledge. The containers are the same as on a Linux Docker host
(`docker/docker-compose.yml`, the GHCR images for `linux/amd64` and `linux/arm64`). What changes is how the
installation is started, configured, updated, backed up and restored on the person's own computer.

## 1. Positioning and limits

Grafioschtrader is built for continuous operation. The daily chain of price, dividend, standing-order and
holding jobs runs at fixed UTC times, alarms are evaluated every five minutes, and GTNet peers expect an instance
that is always reachable. A desktop or laptop that sleeps, shuts down or leaves the network does not meet that
expectation. Docker Desktop therefore **is not a target platform on a par with a Linux host**. It is a supported
way in for:

- trying Grafioschtrader with one's own data before deciding on a permanent host;
- a single user whose computer runs on most days, who accepts that prices and bookings are brought up to date only
  while the computer is awake.

The recommendation for permanent use stays unchanged: a Raspberry Pi or another small Linux host with
`docker/bootstrap.sh`, used from the Mac or PC through the browser. The README section and the user-manual page
for Docker Desktop say this in their first paragraph.

A desktop installation does not offer:

| Not offered | Reason |
|---|---|
| Public domain, Let's Encrypt, DuckDNS | Requires inbound ports 80/443 on a machine that is reachable around the clock |
| Access from other devices in the LAN | Ports are published on `127.0.0.1` only (§5.3) |
| GTNet participation | Peers cannot reach `localhost`, and the instance is not online continuously |
| MCP for AI assistants | Needs HTTPS. In local HTTP mode Caddy forwards `X-Forwarded-Proto: http` and the backend refuses every MCP request with 403, including one from a client on the same computer |
| Alarm evaluation while asleep | `AlgoAlarmIndicatorEvaluationTask` scans every five minutes while the application runs; a scan that falls into sleep is not repeated |
| Guaranteed daily runs | The backend (`DailyRunCatchUp`) makes up a missed daily job once, within 24 hours of its scheduled time; a longer gap is closed by the next regular run |

The data of a desktop installation lives in the Docker volumes inside the Docker Desktop VM. *Reset to factory
defaults*, *Clean / Purge data* and uninstalling Docker Desktop delete it. The backup sets of §8 are written to the
installation folder on the Mac or PC and survive such a reset, but not the loss of the computer.

## 2. Decisions

| # | Decision | Choice |
|---|----------|--------|
| 1 | Engines | **Docker Desktop** with Linux containers. **Windows 11 with the WSL 2 backend** is accepted by hand. **macOS on Apple Silicon** is covered in three parts: the scripts by the `macos` CI job on every change (Apple Silicon runner, `/bin/bash` 3.2, BSD tools, §10), the `linux/arm64` images by the Raspberry Pi hosts, and Docker Desktop itself by one manual acceptance run on a rented Apple Silicon Mac (for example Scaleway Apple silicon or AWS EC2 Mac, operated by remote desktop; Apple's licence sets a minimum rental period of 24 hours) before the release that ships stage 2. Without that run the README marks macOS as tested by CI only. Intel Macs and Windows 10 are expected to work and are marked untested until a run on such a machine has been documented. OrbStack, Colima and Rancher Desktop are not tested. The supported operating-system versions are those Docker publishes for Docker Desktop; the README links to them. |
| 2 | Script base | **One code base in bash.** `install.sh`, `update.sh`, `uninstall.sh` and the new `backup.sh` / `restore.sh` are made portable. There is no PowerShell port. `update.sh` alone carries the release-file manifest, conflict detection, backup verification and self-replacement; a second implementation would drift from it. |
| 3 | Shell on Windows | **Git Bash from Git for Windows.** It brings GNU bash, grep, sed, tar and coreutils. A WSL distribution is not required. A helper container that runs the scripts was rejected: Compose resolves bind-mount paths (`./config`, `./mariadb-init`, `./duckdns-update.sh`) in the client, and the Docker Desktop daemon cannot see a path that exists only inside such a container. |
| 4 | Shell on macOS | **The system `/bin/bash` 3.2 with the BSD tools.** Homebrew is not required. |
| 5 | Network exposure | **Local only.** No domain prompt. A desktop overlay file (§5.3) publishes only the web port and the Mailpit port, both on `127.0.0.1`. `docker-compose.yml` itself stays unchanged, so Linux hosts are not affected. |
| 6 | Outgoing mail | The installer offers **SMTP or a local mailbox** (Mailpit, §7). |
| 7 | Daily schedule | The randomized morning chain moves to a **daytime window starting at 09:00 local time** (§9). |
| 8 | Missed daily jobs | **No mechanism of its own.** The backend catch-up (`DailyRunCatchUp`, `gt.schedule.catchup`, on by default) makes up a daily job missed during sleep or shutdown once within 24 hours, keeping the offsets of the morning chain. |
| 9 | Backup and restore | **Backup sets** (dump, `.env`, `config/`, version) written by `backup.sh` and by `update.sh`, and loaded again by `restore.sh` (§8). |
| 10 | `gt_to_g_rename.sh` | **Not ported.** It needs bash 4 (`declare -A`) and GNU `readlink -f` / `chmod --reference`. A desktop installation is newer than the `gt.` → `g.` rename, so `update.sh` skips the script there. |
| 11 | Platform detection | §3. The result is stored as `GT_PLATFORM=desktop` in `.env`. The engine is checked again before every later operation, because the active Docker context can change at any time. |
| 12 | Number of users | The desktop default for `GT_ALLOWED_USERS` is `1`. `UserServiceImpl` counts enabled users (`countByEnabled(true)`), so the first account that confirms takes the only place; the closing message tells the person to register first with the admin address. |
| 13 | Instances per engine | **One.** `docker-compose.yml` fixes `name: grafioschtrader`, so a second installation folder on the same engine would address the same containers and the same `db_data`. |
| 14 | Image version | A desktop installation stores the **resolved release number** in `GT_VERSION`, never `latest`. Publishing a GitHub Release starts the GHCR build (`.github/workflows/docker.yml`), so for a while the release archive exists while its images do not. |

## 3. Platform mode and engine checks

`install.sh` determines the mode once, before the first question:

```bash
detect_platform() {
  case "$(uname -s)" in Darwin|MINGW*|MSYS*|CYGWIN*) echo desktop; return ;; esac
  ensure_docker_autostart          # Linux: still before the first 'docker info', see below
  [ "$(docker info --format '{{.OperatingSystem}}' 2>/dev/null)" = "Docker Desktop" ] && { echo desktop; return; }
  echo server
}
```

On Linux `ensure_docker_autostart` runs before the `docker info` probe, as the comment above it in `install.sh`
requires: socket activation lets `docker info` start the daemon, after which `systemctl is-active` hides a disabled
boot service. For Docker Desktop for Linux the function already returns early, because its endpoint lies under the
user's home directory.

An existing `.env` keeps its value. A missing key means `server`, so every installation made before this feature
keeps its behaviour without a change to its `.env`.

`desktop_engine_check` (in `gt-portable.sh`, §4.1) runs in desktop mode in `desktop-setup.sh`, in `install.sh` and
at the start of `update.sh`, `backup.sh`, `restore.sh` and `uninstall.sh`. It stops with a message that names the
active context (`docker context show`) when:

- `docker info --format '{{.OSType}}'` is not `linux` (Windows-container mode of Docker Desktop);
- the endpoint of `docker context inspect --format '{{.Endpoints.docker.Host}}'` is neither a Unix socket under the
  user's home directory nor `npipe:////./pipe/dockerDesktopLinuxEngine` (a remote engine or another engine selected
  through `DOCKER_HOST` / `DOCKER_CONTEXT`);
- `docker compose up --help` does not list `--wait-timeout`;
- for every operation except installation: `docker compose ps -a --format '{{.Service}}'` does not list `mariadb`,
  i.e. the active engine does not hold this installation.

## 4. Portable scripts

The scripts keep their behaviour on Linux. Every construct below either fails on macOS (BSD tools, bash 3.2) or in
Git Bash, or gives a wrong answer there without failing.

### 4.1 Shared helpers

A new file `docker/gt-portable.sh` is sourced by `install.sh`, `update.sh`, `uninstall.sh`, `backup.sh` and
`restore.sh`. It contains only functions:

| Function | Replaces | Implementation |
|---|---|---|
| `env_get KEY` | `grep -oP "^KEY=\K.*" .env` | Reads the **last** line of the key, which is the one Compose uses and the one `container_ipv6_setting` already takes (`tail -n 1`). Strips a trailing CR, then decodes the quoting of §4.4. `grep -oP` without `-m1` returns every matching line today, so a duplicated key yields a multi-line value. |
| `env_set KEY VALUE` | `sed -i "s/^KEY=.*/…/" .env`, `sed -i '/^KEY=/d' .env` | Writes the complete new content into `mktemp .env.XXXXXX` in the same directory (created `0600`), with every earlier line of the key removed and one line in the quoting of §4.4 put in place of the first occurrence, or appended. Then `mv -f` over `.env`. An interruption leaves the old `.env` intact. |
| `env_check_duplicates` | — | Lists keys that occur more than once in `.env`. `install.sh` and `update.sh` print them as a warning; the last definition counts. |
| `file_sha256 FILE` / `stream_sha256` | `sha256sum` | `sha256sum` when present, else `shasum -a 256`; the stream variant hashes standard input, for `git show` output. |
| `with_timeout SECONDS CMD…` | `timeout 120 git …` | `timeout` when present. Otherwise the command runs in the background, a watchdog subshell sends `TERM` after N seconds and `KILL` five seconds later, and the exit status of the command is returned (124 on expiry, as GNU `timeout` reports). |
| `version_sort` | `sort -V` | `sort -t. -k1,1n -k2,2n -k3,3n -k4,4n`. Release numbers have three or four parts (`0.40.5`, `0.40.5.1`). |
| `copy_mode SRC DST` | `chmod --reference=SRC DST` | `chmod 755` when SRC is executable, else `chmod 644`. |
| `tar_extract_members ARCHIVE DIR PATTERN…` | `tar -xz … --wildcards` | Adds `--wildcards` only when `tar --version` reports GNU tar. bsdtar on macOS matches patterns by default and rejects the option. |
| `desktop_engine_check` | — | §3. |
| `gt_backup_set KIND` | dump block of `update.sh` | §8. |

### 4.2 Inventory

| Location | Construct | Fails on | Change |
|---|---|---|---|
| `install.sh:69`, `:279–281` | `grep -oP` | macOS | `env_get` |
| `update.sh:52–53`, `:281`, `:296`, `:321` | `grep -oP` | macOS | `env_get` |
| `update.sh:96` (`resolve_release`) | `grep -m1 -oP` on the GitHub API answer | macOS | §4.3 |
| `update.sh:164` (`checkout_position`) | PCRE look-ahead | macOS | §4.3 |
| `update.sh:416` (`build_locally`) | `grep -m1 -oP '<version>\K[^<]+'` | macOS | `sed -n 's/.*<version>\([^<]*\)<\/version>.*/\1/p' \| head -n 1` |
| `install.sh:248`, `update.sh:316` | `sed -i` without suffix | macOS | `env_set` |
| `update.sh:86`, `:135`, `:145` | `sha256sum` | macOS | `file_sha256`, `stream_sha256` |
| `update.sh:112–113` | `timeout` | macOS | `with_timeout` |
| `update.sh:99` | `sort -V` | older macOS | `version_sort` |
| `update.sh:122` | `tar --wildcards` | macOS | `tar_extract_members` |
| `update.sh:264` | `chmod --reference` | macOS | `copy_mode` |
| `update.sh:344` | `zcat` | macOS (expects `.Z`) | `gzip -dc` |
| `install.sh:145–152` (`port_in_use`) | `ss`, `netstat -tln` | macOS, Windows | §4.5 |
| `install.sh:426–428` | `/proc/meminfo` | macOS, Windows | §4.6 |
| `install.sh:521` | `hostname -I` | macOS | Desktop mode prints `http://localhost[:port]/grafioschtrader/` |
| `install.sh:28–60` (`ensure_docker_autostart`) | `systemctl` | macOS, Windows | Not called on macOS or Windows (§3) |
| `install.sh:55` | `"${admin[@]}"` on a possibly empty array under `set -u` | bash 3.2 | `${admin[@]+"${admin[@]}"}` |
| `install.sh:466–472` (`.env` heredoc) | unquoted `MAIL_PASSWORD=${MAIL_PASSWORD}` and others | all platforms | Every value goes through the quoting of §4.4 |
| `util/shellscripts/gtcronrandom.sh:173–174` | `date -d` | macOS | On `Darwin` the `date '+%z'` branch is taken directly; `date -d` is not called there |
| `util/shellscripts/gtcronrandom.sh:220`, `:222` | `sed -i`, GNU address `0,/re/` on `PROP_FILE` | macOS | One `awk` pass that replaces the active line of the weekly key, or else the first commented template line, written to a `mktemp` file beside `PROP_FILE` and moved over it |
| `util/shellscripts/gtcronrandom.sh:285`, `:288` | same, on `tmp_file` | macOS | The same `awk` pass on the temporary file the chain loop already uses |
| `docker/test-update.sh`, `docker/test-duckdns.sh` | `sha256sum`, `grep -oP`, `sed -i` in the tests themselves | macOS | Same helpers; the tests source `gt-portable.sh` |

Rule for every later edit to these scripts: an array is expanded as `${a[@]+"${a[@]}"}` unless a length check
guards it, and no bash-4 feature is used (`declare -A`, `mapfile`, `${v,,}`, negative indices). The macOS CI job
(§10) runs every script, including the child scripts the tests start, with `/bin/bash`.

### 4.3 Parsing GitHub answers

`resolve_release` keeps its fallback. `grep -oP` ends with status 1 when the answer carries no tag, and that status
starts the `git ls-remote` branch today. `sed -n … | head -n 1` ends with status 0 even without output, so the
result goes into a variable and the fallback runs when the variable is empty:

```bash
tag="$(curl -fsSL "$GT_RELEASE_API" 2>/dev/null \
  | sed -n 's/.*"tag_name": *"V\([0-9][0-9.]*\)".*/\1/p' | head -n 1)"
[ -n "$tag" ] || tag="$(git ls-remote --tags --refs "$GT_REPO_URL" 2>/dev/null \
  | sed -n 's#.*refs/tags/V\([0-9][0-9.]*\)$#\1#p' | version_sort | tail -n 1)"
```

A rate-limited or HTML answer of `api.github.com` thus still reaches the fallback.

`checkout_position` reads the comparison status with an extended expression, in which `|` is the alternation:

```bash
curl -fsSL "$GT_COMPARE_API/$tag...$head?per_page=1" 2>/dev/null \
  | grep -m1 -oE '"status": *"(identical|ahead|behind|diverged)"' \
  | sed 's/.*"\([a-z]*\)"$/\1/'
```

### 4.4 Quoting in `.env`

Compose interpolates `$` in unquoted and double-quoted values of `.env` and ends an unquoted value at ` #`. An SMTP
password with `$`, `#`, a space or a quote reaches the backend altered today. `env_quote VALUE` produces:

- the bare value when it consists only of `A–Z a–z 0–9 _ . / : @ , + -`;
- otherwise `'value'` when the value contains no `'`;
- otherwise `"value"` with `\` → `\\`, `"` → `\"` and `$` → `$$`.

`env_get` reverses exactly these three forms. The `.env` heredoc of `install.sh` and `env_set` both use
`env_quote`. A test (§10) writes a password containing a space, `$`, `#`, `'` and `"` and checks that
`docker compose config` renders the same string that `env_get` returns.

### 4.5 Listening ports

```bash
port_in_use() {
  case "$(uname -s)" in
    Darwin) lsof -nP -iTCP:"$1" -sTCP:LISTEN >/dev/null 2>&1 ;;
    MINGW*|MSYS*|CYGWIN*)
      netstat -ano -p TCP 2>/dev/null | grep -qE "[:.]$1[[:space:]]+([0-9.]+|\[[^]]*\]):0[[:space:]]" ;;
    *) # existing ss / netstat -tln branch, unchanged
  esac
}
```

In Git Bash `netstat` is the Windows `netstat.exe`. The current `netstat -tln` call makes it print its usage, so
every port is reported as free. Windows translates the state column (a German system prints `ABHÖREN`), so the
pattern does not use it. A listening socket is recognized by its remote address `0.0.0.0:0` or `[::]:0`. Port 80
is often held by `http.sys` (IIS, the "World Wide Web Publishing" service), so this check matters on Windows.

An alternative port entered at the prompt must be a number from 1024 to 65535, must differ from the other port the
installation publishes (web and Mailpit), and must pass `port_in_use`. A conflict that appears only at start-up is
reported from the failed `docker compose up` with the port named.

### 4.6 Memory sizing

`install.sh` reads the memory available to containers from the engine:

```bash
mem_mb=$(( $(docker info --format '{{.MemTotal}}' 2>/dev/null || echo 0) / 1024 / 1024 ))
[ "$mem_mb" -gt 0 ] || mem_mb=<value from /proc/meminfo, else 4096>
```

On Linux this is the host memory, which is what `/proc/meminfo` gives today. On Docker Desktop it is the memory
limit of the VM, and that limit, not the RAM of the Mac or PC, bounds `JAVA_OPTS` and `DB_INNODB_BUFFER_POOL_SIZE`.
The existing three tiers stay. Below 3000 MB desktop mode adds a warning. On macOS it names *Settings → Resources →
Memory*. On Windows with the WSL 2 backend it names `memory=` in section `[wsl2]` of `%UserProfile%\.wslconfig`,
adds that this limit applies to every WSL distribution of the user, not only to Docker, and adds that it takes
effect after `wsl --shutdown`.

## 5. Desktop mode of `install.sh`

### 5.1 Preflight

- `desktop_engine_check` (§3).
- **One installation per engine.** Before secrets are generated, `install.sh` looks for containers and volumes of
  the Compose project (`docker ps -a --filter label=com.docker.compose.project=grafioschtrader`,
  `docker volume ls --filter label=com.docker.compose.project=grafioschtrader`). If it finds any while this folder
  has no `.env`, it stops. It names the volumes and points to the folder that holds them, or to `restore.sh` when
  that folder is lost. An `.env` in this folder after a failed first start is taken up through the existing
  *keep the configuration* path, which keeps the database passwords.
- `ensure_docker_autostart` is not called. Instead `install.sh` tells the person to enable *Start Docker Desktop
  when you sign in* (Settings → General). With `restart: unless-stopped` the stack comes back whenever Docker
  Desktop starts.
- **No local build.** The offer to build missing images from source (`docker-compose.build.yml`) is not made: a
  desktop installation holds `docker/` and two helper scripts, not the backend and frontend sources. Missing images
  of the pinned release stop the installation with *"The images of V<version> are not published yet. Run the setup
  again in about 30 minutes."*

### 5.2 Questions

| Server mode | Desktop mode |
|---|---|
| Domain, LAN address, DuckDNS | Not asked. `GT_SITE_ADDRESS=:80`. |
| Host ports (only if taken) | Only the web port, plus the Mailpit port when chosen (§4.5). Port 443 is not published (§5.3). |
| Admin email | Unchanged. |
| SMTP | *"Send mail through an SMTP server, or keep it in a local mailbox on this computer?"* (§7). |
| Maximum number of users | Default `1`. |

### 5.3 Desktop overlay

`install.sh` writes into `.env`:

```properties
GT_PLATFORM=desktop
GT_VERSION=<resolved release number>
COMPOSE_FILE=docker-compose.yml:docker-compose.desktop.yml
COMPOSE_PATH_SEPARATOR=:
GT_CONTAINER_IPV6=off
```

The new file `docker/docker-compose.desktop.yml`:

```yaml
services:
  web:
    ports: !override
      - "127.0.0.1:${GT_HTTP_PORT:-80}:80"
  mailpit:
    image: axllent/mailpit:vX.Y.Z      # the full version tested in stage 2
    profiles: ["mailpit"]
    restart: unless-stopped
    environment:
      MP_DATABASE: /data/mailpit.db
    volumes:
      - mailpit_data:/data
    ports:
      - "127.0.0.1:${GT_MAILPIT_PORT:-8025}:8025"

volumes:
  mailpit_data:
```

- `!override` replaces the three port entries of `docker-compose.yml` with the single web port. Port 443 and
  `443/udp` serve no purpose in local mode and would otherwise need a free host port of their own.
- The address `127.0.0.1` is fixed in the overlay, not taken from a variable. A changed variable must not make the
  plain-HTTP login or the mailbox readable from the LAN.
- Compose reads `COMPOSE_FILE` and `COMPOSE_PATH_SEPARATOR` from the project `.env`. The explicit separator makes the
  value the same on macOS and on Windows, whose default separator is `;`. So every plain `docker compose` call of the
  scripts, including `uninstall.sh --profile '*'`, uses the overlay without a `-f` option.
- `install.sh` checks the result once: `docker compose config --format json` must show exactly one published port for
  `web`, with `host_ip` `127.0.0.1`. A Compose version without the `!override` merge tag fails this check before
  anything starts.
- `GT_CONTAINER_IPV6=off` uses the existing switch in `docker/container-ipv6.sh` (`container_ipv6_setting`). The
  host routes that helper reads say nothing about the Docker Desktop VM.

`docker-compose.yml` stays unchanged. Its `"80:80"` form publishes on all IPv4 and IPv6 addresses of a Linux host,
and DS-Lite and IPv6-only hosts depend on that.

### 5.4 Public base address

The password-reset link and passkeys depend on the global parameter `g.public.base.url`. Its Flyway default is
`none` (`V0_40_1__sign_in_methods.sql`).

- `PasswordResetService` builds the link as `base + g.frontend.path + "/passwordreset#token=…"` and uses an empty
  string when the parameter is not set. With `none`, the mail carries the token but no usable link.
- `PasskeyRelyingParty.current` offers passkeys only when the address parses (`PublicBaseUrl.parse` accepts `http`
  only for `localhost` and `127.0.0.1`) **and** its host is a DNS name (`PublicBaseUrl.isDnsName`). `localhost`
  qualifies; `127.0.0.1` does not.
- Only the registration link takes its address from the request: `UserResource.createUserForVerification` uses the
  `Referer` header.

After the first healthy start `install.sh` sets the parameter in desktop mode:

```sql
UPDATE globalparameters SET property_string = 'http://localhost:<port>'
 WHERE property_name = 'g.public.base.url'
   AND (property_string IS NULL OR property_string = 'none' OR property_string LIKE 'http://localhost%');
```

The port is omitted for 80. The path stays out of the value; `g.frontend.path` (`/grafioschtrader`) supplies it.
A value with any other host was set by the person and is left alone. A re-run of `install.sh` with another port
rewrites a `http://localhost…` value. The relying-party id stays `localhost`, so registered passkeys keep working,
and the allowed origin follows the port. The backend holds `Globalparameters` in the Hibernate second-level cache,
so `install.sh` restarts the backend after the update (`docker compose restart backend`) and waits for `healthy`
again.

Every URL that `install.sh` prints uses `localhost`, never `127.0.0.1`.

### 5.5 Closing message

- `http://localhost[:port]/grafioschtrader/`, and the Mailpit URL when the local mailbox was chosen.
- *"Register first with <admin email>: this installation allows <n> user(s), and the first confirmed account takes
  a place."*
- *"Your data lives inside Docker Desktop. 'Reset to factory defaults', 'Clean / Purge data' and uninstalling Docker
  Desktop delete it. Backups are written to <absolute path of docker/backups> on this computer and survive that, but
  not the loss of the computer. Copy them elsewhere."*, together with the launcher names of §6.3.
- The sentence from §1 that a permanently running host is the recommended setup.

## 6. Entry points

### 6.1 macOS

In Terminal:

```bash
curl -fsSLo /tmp/gt-desktop-setup.sh https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.sh && bash /tmp/gt-desktop-setup.sh
```

Download and run are two steps joined by `&&`, so a failed download never runs anything. `bash file` keeps standard
input on the terminal, which the `read` prompts of `install.sh` need.

### 6.2 Windows

In PowerShell:

```powershell
irm https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.ps1 | iex
```

`irm | iex` is not subject to the execution policy, whose client default (`Restricted`) refuses a downloaded `.ps1`
file. A failed `irm` is a terminating error that PowerShell prints, and `iex` then receives nothing. The README also
shows the two-step form (`irm … -OutFile $f` followed by `powershell -NoProfile -ExecutionPolicy Bypass -File $f`).

`docker/desktop-setup.ps1` is a bootstrapper with no installation logic:

1. Checks `docker info`. If Docker Desktop is not running, it says so and stops.
2. Finds `bash.exe` in this order: `InstallPath` under `HKLM:\SOFTWARE\GitForWindows`, the same under
   `HKCU:\SOFTWARE\GitForWindows` (per-user installation), `$env:ProgramFiles\Git`,
   `$env:LOCALAPPDATA\Programs\Git`, each with `\bin\bash.exe`. The path must exist and `bash --version` must report
   `msys` or `mingw`, which rules out the WSL launcher `C:\Windows\System32\bash.exe`.
3. If none is found and `winget` exists, it asks *"Install Git for Windows with winget now?"* and runs
   `winget install --id Git.Git -e --source winget`, then searches again. Without `winget`, which some Windows 10
   builds lack, it names the download page of Git for Windows and stops.
4. Downloads `desktop-setup.sh` into a new private directory under `$env:TEMP` and runs it with that `bash.exe`.
   It passes the script path as its own argument, so spaces and umlauts in the user name do not split it, and it
   ends with the exit code of bash. The target directory is `%USERPROFILE%\Grafioschtrader`, not `Documents`, which
   OneDrive often redirects.

The Windows launchers set `MSYS_NO_PATHCONV=1`. It stops Git Bash from rewriting arguments that look like POSIX
paths before they reach native programs such as `docker.exe`. No call of the scripts relies on that rewriting. The
Windows CI job (§10) runs all script tests with the variable set, so a call that needs the rewriting fails there.

On Windows `umask 077` does not restrict files. The installation folder inherits the ACL of the user profile, which
excludes other non-administrator users. A `GT_HOME` outside the profile carries the ACL of its location, and the
README says so.

### 6.3 `desktop-setup.sh`

The script is self-contained: it cannot source `gt-portable.sh`, which it has yet to download, so it carries its
own copies of the few helpers it needs.

1. `desktop_engine_check` (its own copy, §3).
2. Resolves the newest release once (§4.3) and keeps the number for every later step.
3. Target directory `${GT_HOME:-$HOME/Grafioschtrader}`. It must not exist or must be empty. A folder that already
   holds `docker/.env` is pointed to the Update launcher. Any other non-empty folder stops the script, because it
   may hold an edited configuration.
4. Downloads `archive/refs/tags/V<version>.tar.gz` into a new private temporary directory (`mktemp -d`, `0700`)
   and checks that `curl` succeeded and that the archive lists `docker/docker-compose.desktop.yml` and
   `docker/gt-portable.sh`. A release older than desktop support lacks them; the script then stops with *"The newest
   release does not support Docker Desktop yet."*
5. Checks with `docker manifest inspect` that both `ghcr.io/grafioschtrader/grafioschtrader-backend:<version>` and
   `…-web:<version>` exist. Otherwise it stops with the message of §5.1.
6. Extracts `docker/` and `util/shellscripts/{gt_to_g_rename.sh,gtcronrandom.sh}` into the temporary directory
   (`tar_extract_members`), writes `docker/.gt-deployment.sha256`, then moves the tree into the target directory.
   The layout is the one `update.sh` expects (`docker/` with `../util/shellscripts`).
7. Runs `bash docker/install.sh` with `GT_VERSION=<version>` in the environment, which `install.sh` writes into
   `.env` instead of `latest` in desktop mode.

The manifest uses the file selection and the relative paths of `refresh_deployment_files`: every file of the
release under `docker/` and the two helpers, without `docker/config/*` and `docker/.env`, one line
`<sha256>  <release path>` each. Without it, a non-git installation has no baseline (`baseline_hash` finds no
manifest, no git index and, for `latest`, no previous bundle). The first update after a release that changes a
deployment file would then report every changed file as edited on the host and stop.

The script does not touch quarantine attributes. Files that `curl` and `tar` write in a Terminal session carry no
`com.apple.quarantine` attribute, so Gatekeeper does not inspect them and the `.command` launchers open with a
double click. Stage 2 acceptance confirms this by double-clicking, not by `bash ./update.sh`.

### 6.4 Launchers for later use

Shipped in `docker/` and kept current by `update.sh` like every other release file:

| Purpose | macOS | Windows |
|---|---|---|
| Update to the newest release | `Update.command` | `update.cmd` |
| Backup | `Backup.command` | `backup.cmd` |
| Restore | `Restore.command` | `restore.cmd` |
| Uninstall | `Uninstall.command` | `uninstall.cmd` |

- **`.command`**: `#!/bin/bash`, `cd "$(dirname "$0")"`, `bash ./<script>.sh <args> "$@"`, keep the exit status,
  `read -r -p "Press Enter to close"`, `exit` with the kept status. Update passes `latest`. The file is stored with
  the executable bit (`git update-index --chmod=+x`), and `.gitattributes` gets `docker/*.command text eol=lf`.
  `update.sh` replaces files by `mv` of a new file, i.e. under a new inode, so the bash that runs the launcher keeps
  reading the old content.
- **`.cmd`**: cmd.exe re-opens a batch file by name and reads on at the old byte offset after every command, so a
  launcher that `update.sh` replaces while it runs would continue in the middle of the new file. The whole body is
  therefore one parenthesized block, which cmd.exe reads completely before it executes anything:

  ```bat
  @echo off & setlocal EnableDelayedExpansion & (
    powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0gt-bash.ps1" update.sh latest %*
    set "rc=!errorlevel!"
    pause
    exit /b !rc!
  )
  ```

  Delayed expansion is needed because `%errorlevel%` inside a block is expanded when the block is read.
  `docker/gt-bash.ps1` contains the bash lookup of §6.2 step 2, sets `MSYS_NO_PATHCONV=1`, passes every argument
  separately and ends with the exit code of bash. PowerShell parses a script completely before running it, so
  replacing `gt-bash.ps1` during an update is safe. `.gitattributes` already keeps `*.cmd` and `*.ps1` in CRLF.

**Self-replacement of `update.sh` on Windows.** `update.sh` replaces itself with `mv -f update.sh.gt-new update.sh`
while bash still reads it. Stage 2 starts with a proof on a Windows machine, before any launcher code is written:
can Git Bash rename over a script that the same process has open, and do `update.cmd` and `gt-bash.ps1` survive
being replaced by the update they run? If the rename fails, `gt-bash.ps1` runs a copy of `update.sh` from
`$env:TEMP` and passes `GT_DOCKER_DIR`. `update.sh` then changes into `${GT_DOCKER_DIR:-$(dirname "$0")}` and
sources `gt-portable.sh` and `container-ipv6.sh` from there. Its re-execution with `GT_DEPLOYMENT_REFRESHED=1` runs
the newly installed `update.sh` in the installation folder, which does not replace itself a second time.

### 6.5 `update.sh` in desktop mode

- `desktop_engine_check` before anything else.
- The target is resolved to a release number (`latest` → `resolve_release`), and that number, not `latest`, is
  written into `GT_VERSION`.
- Before the deployment files are touched (section *1b*): the release archive must contain
  `docker/docker-compose.desktop.yml`, and `docker manifest inspect` must find both images of the target release.
  Otherwise the script stops with nothing changed and the running stack keeps running. This also covers an explicit
  update to a release older than desktop support.
- `gt_to_g_rename.sh` is not called.
- A failed `docker compose pull` does not lead to the offer to build from source.

## 7. Local mailbox (Mailpit)

The Mailpit service and its volume are part of the desktop overlay (§5.3). Only the web interface (container port
8025) is published, on `127.0.0.1`. SMTP (container port 1025) stays inside the Compose network.

When the local mailbox is chosen, `install.sh` writes, each line once through `env_set`:

```properties
COMPOSE_PROFILES=mailpit
MAIL_HOST=mailpit
MAIL_PORT=1025
MAIL_USER=grafioschtrader@localhost.invalid
MAIL_PASSWORD=
MAIL_SMTP_AUTH=false
MAIL_SMTP_SSL=false
MAIL_SMTP_STARTTLS=false
```

- `MAIL_USER` must be a valid address, because `MailExternalService` sets it as the sender
  (`setFrom(new InternetAddress(springMailUsername))`) and registration sends the confirmation synchronously. With
  `MAIL_SMTP_AUTH=false` it is not used for authentication. The container healthcheck does not reveal a broken mail
  configuration, because the image sets `MANAGEMENT_HEALTH_MAIL_ENABLED=false`.
- The `.env` heredoc of `install.sh` writes `MAIL_SMTP_AUTH` from the chosen mode instead of the fixed `true` it
  writes today, in both modes.

Messages are kept in `mailpit_data`, so a password-reset mail survives a restart. Security notices, alarms and
password resets reach only this mailbox. On a computer shared with other people, every local user can open
`http://localhost:8025`. The closing message and the README say both.

Switching modes by re-running `install.sh`:

- **Mailpit → SMTP**: `docker compose --profile mailpit stop mailpit` and `docker compose --profile mailpit rm -f
  mailpit`, as `install.sh` already does for the DuckDNS updater when its profile is dropped. The volume stays for a
  later switch back.
- **SMTP → Mailpit**: the container is created again on the existing volume; earlier messages are still there.

`uninstall.sh` runs `docker compose --profile '*'` with the overlay from `.env`, so it removes the Mailpit container
too. `--purge` also deletes `mailpit_data`.

## 8. Backup and restore

### 8.1 Backup set

A backup set is a directory under `docker/backups/`:

```text
docker/backups/manual-2026-12-06-142233/          written by backup.sh
docker/backups/pre-0.41.0-2026-12-06-142233/      written by update.sh before an update to 0.41.0
    database.sql.gz      mariadb-dump --single-transaction --routines --events, verified
    env                  copy of .env
    config/              copy of config/ (schedule, application-production.properties, own Java truststore)
    VERSION              image tag of the running backend and the highest successful Flyway version
```

`gt_backup_set KIND` in `gt-portable.sh` writes it:

1. `umask 077`, then `mktemp -d backups/.incomplete-XXXXXX`. Every file is created with restricted access from its
   first write. On Windows the directory inherits the ACL of the installation folder (§6.2).
2. Starts `mariadb`, waits for `healthy`, dumps into `database.sql.gz`, checks `gzip -t` and at least one
   `CREATE TABLE` (`gzip -dc | grep -c`).
3. Copies `.env` and `config/`. Writes `VERSION` from `docker compose images backend` (the tag the container runs,
   not the value in `.env`) and from `flyway_schema_history`.
4. Renames the directory to `<KIND>-<YYYY-MM-DD-HHMMSS>`. If that name exists, because two calls fell into the same
   second, a numeric suffix is appended. Only a complete set ever carries a final name, so an interrupted run or a
   full disk leaves an `.incomplete-*` directory and never a set that looks valid. The next run removes
   `.incomplete-*` directories older than one day.

`update.sh` (section *3. Database backup*) calls `gt_backup_set pre-<target>`. It does so **before** it writes the
target into `GT_VERSION`, so `env` and `VERSION` describe the installation as it was. Today that write happens before
the dump. The separate files `gt-backup-*.sql.gz`, `gt-env-*.bak` and `gt-config-*.bak` in `docker/` are no longer
written. Existing ones stay where they are.

The Mailpit volume is not part of a set. After the loss of the Docker Desktop VM its messages are gone. The GT
database does not depend on them.

### 8.2 `backup.sh`

`bash backup.sh [--keep N]` writes a `manual-*` set. `--keep N` (default 10) then deletes whole `manual-*` sets
beyond the newest N, including their `env` copies. It runs only after the new set is complete, so a failed backup
never removes a good one. `pre-*` sets are never deleted automatically. The closing line prints the absolute path of
the set and recommends copying it to another device.

### 8.3 `restore.sh`

`bash restore.sh <set directory>` loads a set into this installation. The procedure is the one the README describes
for importing personal data, reduced to an own dump:

1. `desktop_engine_check`; the set is complete (`database.sql.gz` passes `gzip -t`, `env`, `config/`, `VERSION`).
2. The tag in `VERSION` must equal the image tag of this installation. Otherwise the script stops and names the
   update or the release that matches: a dump of an older schema loaded into a newer one leaves the newer tables
   behind, and a newer dump cannot run on older code.
3. If `JASYPT_ENCRYPTOR_PASSWORD` in the set differs from `.env`, the script asks whether to take it over. The data
   provider API keys and the authenticator secrets in the database are encrypted with it, and without the matching
   value they are unreadable. The same question applies to `JWT_SECRET`; a changed value only signs everyone out.
4. Copies `config/` back after asking, keeping the current one as a `pre-restore-*` set first (`gt_backup_set`).
5. `docker compose stop backend web`, `docker compose up -d mariadb`, wait for `healthy`.
6. As root: `DROP DATABASE IF EXISTS`, `CREATE DATABASE`, then `GRANT ALL PRIVILEGES` on the database to the
   application user and to `grafioschtrader@localhost`. The definer account exists because
   `mariadb-init/10-gt-definer.sh` created it when the volume was initialized, also on a fresh volume.
7. `gzip -dc database.sql.gz | docker compose exec -T mariadb mariadb -uroot … --default-character-set=utf8mb4`.
   Then `mariadb-check -a` (MDEV-28327, as in the README import procedure).
8. `docker compose up -d --wait --wait-timeout 1800`.

Credentials are read with `env_get`, never with `source .env`, whose shell rules differ from those of Compose.
`restore.sh` works on Linux hosts as well and replaces the manual restore commands in the README section *Backup and
restore*.

## 9. Desktop schedule window

`util/shellscripts/gtcronrandom.sh` gets `--window-start HH:MM` (local time). It sets `WINDOW_START_MIN`; the window
length (`WINDOW_SLOTS=114`, 1 h 54 min for the anchor, the chain spans 66 min) stays. Without the option the window
starts at 05:00 as today.

`install.sh` and `update.sh` pass `--window-start 09:00` when `GT_PLATFORM=desktop`. The anchor then lies between
09:00 and 10:53 local time. The closing prices of the previous US session are available by then. The guard of the
script is unchanged: it draws only while all six keys are still at their shipped defaults, so a time set by hand is
never moved, and an installation that has already been randomized keeps its slot.

The local time is converted to UTC once, at the time of drawing, and the cron values are UTC. After a change between
summer and winter time the chain runs one hour earlier or later in local time. The README says so.

## 10. Tests and CI

The scripts in `docker/test-*.sh` run in no workflow today. New workflow `.github/workflows/docker-scripts.yml`,
triggered on changes under `docker/**`, `util/shellscripts/gtcronrandom.sh` and the workflow itself:

| Job | Runner | Shell |
|---|---|---|
| linux | `ubuntu-latest` | `bash` |
| macos | `macos-latest` | `/bin/bash` 3.2, first in `PATH`, with GNU coreutils/grep/sed removed from `PATH` if the runner image provides them |
| windows | `windows-latest` | `C:\Program Files\Git\bin\bash.exe`, with `MSYS_NO_PATHCONV=1` |

Each job runs `test-install.sh`, `test-update.sh`, `test-uninstall.sh`, `test-duckdns.sh`, `test-container-ipv6.sh`
and the new `test-backup.sh`, `test-restore.sh` and `test-gtcronrandom.sh`, each as its own named step. `shellcheck`
runs on Linux. The stubs simulate `docker` and `systemctl` through `PATH` and never contact a real engine. They exit
with 99 on an unexpected command, so every new `docker` call needs a stub entry; that is intended. Fixtures copy
`gt-portable.sh` and `docker-compose.desktop.yml` along with the script under test. Server-mode cases stub `uname`
as `Linux` on every runner, so the systemd paths are exercised on macOS and Windows too.

An additional Linux step renders the real Compose configuration with the real Compose binary and a synthetic `.env`,
without starting anything, once for server mode and once for desktop mode with and without the `mailpit` profile.
It asserts services, networks, the declared volumes (including `mailpit_data`) and the host IP and count of the
published ports. Missing top-level declarations, which the stubs let through, fail here.

New cases:

- `test-install.sh`: desktop mode selected by a stubbed `uname` (`Darwin`, `MINGW64_NT-10.0`) and, separately, by
  `docker info --format {{.OperatingSystem}}` → `Docker Desktop`. Asserts: no `systemctl` call; no domain prompt;
  `.env` contains `GT_PLATFORM=desktop`, `COMPOSE_FILE`, `COMPOSE_PATH_SEPARATOR=:`, `GT_CONTAINER_IPV6=off`,
  `GT_ALLOWED_USERS=1`, a numeric `GT_VERSION`; with the local mailbox, the lines of §7 exactly once each; no build
  offer when an image is missing; a stop when project volumes exist and the folder has no `.env`; a stop when
  `OSType` is `windows`. The `.env` mode is `0600` after `env_set` (not on Windows). The quoting round trip of §4.4.
  The `g.public.base.url` update and backend restart for port 80 and for 8080.
- `test-update.sh`: a non-git installation with the manifest written by `desktop-setup.sh` takes a changed release
  file without a conflict. `env_set` of `GT_VERSION` keeps all other lines byte for byte. `gt_to_g_rename.sh` is
  not called with `GT_PLATFORM=desktop`. An archive without `docker-compose.desktop.yml` and a missing image manifest
  both stop before any file changes. The pre-update set records the old version.
- `test-backup.sh`: two runs in the same second yield two sets; `--keep 1` removes the older `manual-*` set
  including its `env` but never a `pre-*` set; a failing dump leaves only an `.incomplete-*` directory.
- `test-restore.sh`: version mismatch stops; a differing `JASYPT_ENCRYPTOR_PASSWORD` asks; the SQL sent to the stub
  contains the drop/create/grant sequence and `mariadb-check -a`.
- `test-gtcronrandom.sh`: `--window-start 09:00` places the anchor in 09:00–10:53 local; on a stubbed `Darwin` no
  `date -d` call is made; the `awk` rewrite gives the same file as the former `sed -i` version for an active key, a
  commented template line and a missing key, both for the weekly key and for the chain.

There is no CI job that starts the real stack on Docker Desktop: the Apple Silicon macOS runners offer no nested
virtualization, so Docker Desktop cannot run there, and Windows runners run Windows containers. The end-to-end check is the manual acceptance of stage 2.

## 11. Documentation

- `docker/README.md`: new section *macOS and Windows (Docker Desktop)* directly after *Quickstart*, starting with
  §1. It covers the setup commands for both systems, the launchers, the memory limit, the data location and its loss
  on a Docker Desktop reset, the backup location, Mailpit and its visibility to local users, passkeys only on
  `localhost`, the ACL of the folder on Windows, the tested combinations of decision 1 with links to Docker's
  system requirements, and the Docker Desktop subscription terms (link, no restatement).
- `docker/README.md`, *Backup and restore* and *Update to a new release*: backup sets, `backup.sh`, `restore.sh`,
  for all installations.
- gt-user-manual: a page *Grafioschtrader on Mac and Windows* under the installation chapter, next to the Docker
  architecture page, in German and English, through the `update-user-manual` skill. It carries the limitations of
  §1.
- GitHub wiki page *Grafioschtrader with Docker*: a short paragraph that links to the README section.

## 12. Stages

### Stage 1 — portable scripts

§4 complete, with the `docker-scripts.yml` workflow for the existing test scripts on all three runners and
`test-gtcronrandom.sh`.

Acceptance:
- The workflow is green on `ubuntu-latest`, `macos-latest` (`/bin/bash` 3.2) and `windows-latest` (Git Bash).
- On an isolated copy of an existing Linux server installation with test data: install re-run with the kept
  configuration, an update and an uninstall with `--dry-run` behave as before (same `.env` content apart from the
  quoting of values that need it, same report).

### Stage 2 — desktop mode, backup sets and restore

§3, §5, §6, §7, §8, §9 and §11, with the new test cases of §10. It starts with the Windows proof of §6.4.

Acceptance, by hand, on **Windows 11 (WSL 2)** and on a **rented Apple Silicon Mac** (decision 1), each with a fresh
Docker Desktop:
- Setup command → install with the local mailbox on an alternative port (for example 8080) → registration with the
  admin address → confirmation link from Mailpit opens `http://localhost:8080/…` → login. Password reset from the
  Mailpit mail opens `http://localhost:8080/grafioschtrader/passwordreset…`. A passkey is registered and used for a
  login. `http://127.0.0.1:8080/grafioschtrader/` offers no passkey.
- Switching Mailpit → SMTP → Mailpit with `install.sh`: port 8025 is closed in SMTP mode, and earlier messages are
  there again after switching back.
- The Update launcher, opened **by double click**, moves an installation from release N−1 to N, including a changed
  deployment file and the replacement of `update.sh`, the launcher and `gt-bash.ps1` themselves. The exit code of a
  deliberately failed update reaches the launcher.
- An update attempt while the images of the target release are not yet published changes nothing, and the stack
  keeps running.
- Restore test: back up with the Backup launcher; on a second, empty Docker Desktop install a fresh installation of
  the same release, then load the set with the Restore launcher; log in with a user created before the backup and
  find a known booking and an own setting in `config/`.
- `backup.sh --keep 1` leaves a `pre-*` set in place.
- Not reachable from a second device in the LAN, and not reachable from the computer itself through the address of
  its LAN adapter (Docker Desktop's port proxy is the component that decides this). The rented Mac has no second
  device in its network; there `lsof -nP -iTCP -sTCP:LISTEN` must list the published ports on `127.0.0.1` only.
- On the rented Mac the Restore test uses a second Docker Desktop reset instead of a second computer: reset to
  factory defaults after the backup, then install afresh and restore.
- A second installation folder, a left-over database volume without `.env`, and a Docker context switched to another
  engine each stop the script without changing the first installation.
- The Uninstall launcher with `--purge` leaves no container and no volume of the project behind.
