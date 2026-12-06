# Grafioschtrader on macOS and Windows with Docker Desktop — Specification

**Code baseline:** backend 0.40.6, highest Flyway script `V0_40_6__task_daily_claim.sql`.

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

`desktop_engine_check` (in `gt-portable.sh`, §4) runs in desktop mode in `desktop-setup.sh`, in `install.sh` and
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

`docker/gt-portable.sh` holds the helpers that `install.sh`, `update.sh`, `uninstall.sh` and the new `backup.sh` and
`restore.sh` share: reading and writing `.env` in the quoting Compose expects (`env_get`, `env_set`, `env_quote`),
hashing, version sorting, archive extraction, timeouts, the port check (`port_in_use`) and the memory the engine gives
the containers (`container_memory_mb`). It gains two functions:

| Function | Purpose |
|---|---|
| `desktop_engine_check [install]` | The engine checks of §3; with `install` the check for an existing `mariadb` service is left out. |
| `gt_backup_set KIND` | Writes a backup set (§8.1) and prints its path. |

Every script keeps to `/bin/bash` 3.2 and the BSD tools of macOS: an array is expanded as `${a[@]+"${a[@]}"}` unless
a length check guards it, no bash-4 feature is used (`declare -A`, `mapfile`, `${v,,}`, negative indices), `.env` is
read with `env_get` and changed with `env_set`, never with `source`, `grep -P` or `sed -i`. The macOS job of the
`docker-scripts.yml` workflow (§10) runs every script with `/bin/bash` and without GNU tools in `PATH`.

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
- **Memory.** `container_memory_mb` reports the memory limit of the Docker Desktop VM, not the RAM of the Mac or PC,
  and that limit sizes `JAVA_OPTS` and `DB_INNODB_BUFFER_POOL_SIZE` through the existing three tiers. Below 3000 MB
  desktop mode adds a warning. On macOS it names *Settings → Resources → Memory*. On Windows with the WSL 2 backend it
  names `memory=` in section `[wsl2]` of `%UserProfile%\.wslconfig`, adds that this limit applies to every WSL
  distribution of the user, not only to Docker, and that it takes effect after `wsl --shutdown`.
- **No local build.** The offer to build missing images from source (`docker-compose.build.yml`) is not made: a
  desktop installation holds `docker/` and two helper scripts, not the backend and frontend sources. Missing images
  of the pinned release stop the installation with *"The images of V<version> are not published yet. Run the setup
  again in about 30 minutes."*

### 5.2 Questions

| Server mode | Desktop mode |
|---|---|
| Domain, LAN address, DuckDNS | Not asked. `GT_SITE_ADDRESS=:80`. |
| Host ports (only if taken) | Only the web port, plus the Mailpit port when chosen, each through `ask_free_port` with the other as the port to differ from. Port 443 is not published (§5.3). |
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
    image: axllent/mailpit:v1.34.1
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
2. Resolves the newest release once, as `resolve_release` of `update.sh` does (GitHub API, with `git ls-remote` as
   fallback), and keeps the number for every later step.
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
while bash still reads it. Git Bash renames over a script that the same process has open, and the running bash goes
on with the content it opened, as on Linux and macOS. The launchers survive their own replacement too: a
parenthesized `update.cmd` executes none of the lines of its new file, the replaced `gt-bash.ps1` runs to its end,
and the exit code of `update.sh` reaches the launcher. No copy of `update.sh` outside the installation folder is
needed.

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

The workflow `.github/workflows/docker-scripts.yml` runs every `docker/test-*.sh` as its own step on `ubuntu-latest`,
`macos-latest` (`/bin/bash` 3.2, GNU tools removed from `PATH`) and `windows-latest` (Git Bash with
`MSYS_NO_PATHCONV=1`), `shellcheck` on Linux, and on Linux `test-compose.sh`, which renders the real Compose
configuration with a synthetic `.env` without starting anything. The new `test-backup.sh` and `test-restore.sh` become
steps of all three jobs. The stubs simulate `docker` and `systemctl` through `PATH` and never contact a real engine.
They exit with 99 on an unexpected command, so every new `docker` call needs a stub entry; that is intended. Fixtures
copy `gt-portable.sh` and `docker-compose.desktop.yml` along with the script under test. Server-mode cases stub
`uname` as `Linux` on every runner, so the systemd paths are exercised on macOS and Windows too.

`test-compose.sh` renders desktop mode as well, with and without the `mailpit` profile, and asserts the declared
volumes (including `mailpit_data`) and that `web` and `mailpit` publish exactly one port each, on `127.0.0.1`.

New cases:

- `test-install.sh`: desktop mode selected by a stubbed `uname` (`Darwin`, `MINGW64_NT-10.0`) and, separately, by
  `docker info --format {{.OperatingSystem}}` → `Docker Desktop`. Asserts: no `systemctl` call; no domain prompt;
  `.env` contains `GT_PLATFORM=desktop`, `COMPOSE_FILE`, `COMPOSE_PATH_SEPARATOR=:`, `GT_CONTAINER_IPV6=off`,
  `GT_ALLOWED_USERS=1`, a numeric `GT_VERSION`; with the local mailbox, the lines of §7 exactly once each; no build
  offer when an image is missing; a stop when project volumes exist and the folder has no `.env`; a stop when
  `OSType` is `windows`. The `g.public.base.url` update and backend restart for port 80 and for 8080.
- `test-update.sh`: a non-git installation with the manifest written by `desktop-setup.sh` takes a changed release
  file without a conflict. `gt_to_g_rename.sh` is not called with `GT_PLATFORM=desktop`. An archive without `docker-compose.desktop.yml` and a missing image manifest
  both stop before any file changes. The pre-update set records the old version.
- `test-backup.sh`: two runs in the same second yield two sets; `--keep 1` removes the older `manual-*` set
  including its `env` but never a `pre-*` set; a failing dump leaves only an `.incomplete-*` directory.
- `test-restore.sh`: version mismatch stops; a differing `JASYPT_ENCRYPTOR_PASSWORD` asks; the SQL sent to the stub
  contains the drop/create/grant sequence and `mariadb-check -a`.
- `test-gtcronrandom.sh`: `--window-start 09:00` places the anchor in 09:00–10:53 local; an invalid value stops
  the script without a change to the file.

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

### Stage 2 — desktop mode, backup sets and restore

§3, §5, §6, §7, §8, §9 and §11, with the new test cases of §10.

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
