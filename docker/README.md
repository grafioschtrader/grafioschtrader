# Grafioschtrader with Docker

Run a complete Grafioschtrader instance — database, backend, web server with
automatic HTTPS — with a few commands. No Java, Node.js, Maven or web server
setup required. Works on x86-64 servers and on a Raspberry Pi 4/5 (64-bit OS,
ARM64) alike.

This file is the complete reference. The compact guide for installing, updating
and removing an installation is the wiki page [Grafioschtrader with
Docker](https://github.com/grafioschtrader/grafioschtrader/wiki/Grafioschtrader-with-Docker).
For an overview of the containers, their communication paths and the locations
of persistent data and configuration, see [Docker Architecture in the
Grafioschtrader user manual](https://grafioschtrader.github.io/gt-user-manual/en/intro/installationupdate/easyinstall/dockerarchitecture/).

## Quickstart

Requirements: [Docker Engine](https://docs.docker.com/engine/install/) with the
Compose plugin (both included in Docker Desktop and in the standard
`get.docker.com` install).

On a Mac or a Windows PC with Docker Desktop, follow
[macOS and Windows (Docker Desktop)](#macos-and-windows-docker-desktop) instead.

On a fresh Debian 12 or 13, Ubuntu 22.04, 24.04 or 26.04 or Raspberry Pi OS 64-bit
host based on Debian 12 or 13, `bootstrap.sh` does everything in one step: it
installs Docker from Docker's package repository, creates the user
`grafioschtrader`, downloads the installation files and runs `install.sh` as this
user. Only this script needs root rights, and it can be run again safely. It stops
with an error, without removing anything, on any other release, because releases
out of support receive no security updates, and when packages that conflict with
Docker Engine are installed. On Ubuntu 22.04 it warns that standard support ends
in April 2027. `update.sh` keeps working on an existing installation on an older
Debian or Ubuntu release and only warns at the end.

```bash
curl -fsSLO https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/bootstrap.sh
sudo bash bootstrap.sh
```

The remaining steps of this section apply when Docker is already installed.

For a local systemd-managed Docker Engine, the installer enables boot startup and
starts `docker.service` before checking the daemon. It uses `sudo` when needed;
membership in the `docker` group alone cannot configure the system service.
Docker Desktop, rootless and remote Docker endpoints keep their own startup
configuration. On those installations, arrange automatic startup on the engine
host separately.

The installer waits up to 30 minutes for the stack's healthchecks, including
database migrations, before reporting success. This requires a Compose plugin
supporting `up --wait --wait-timeout`. A failed start or timeout exits with an
error and prints commands for inspecting the containers and logs. These checks
also apply when keeping an existing `.env`.

```bash
# 1. Get the docker/ directory (no full clone needed)
git clone --depth 1 https://github.com/grafioschtrader/grafioschtrader.git
cd grafioschtrader/docker

# 2. Run the interactive installer
bash install.sh          # or: chmod +x install.sh && ./install.sh

# 3. Open the printed URL and register with your admin email address
```

The installer asks for:

| Question | Meaning |
|----------|---------|
| Domain (optional) | With a domain you get automatic HTTPS via Let's Encrypt. Without one, GT runs on plain HTTP in your local network. |
| LAN address (with a domain) | Adds a second, plain HTTP site at this address, see [Internet-reachable with automatic HTTPS](#internet-reachable-with-automatic-https). `-` for none. |
| DuckDNS (optional) | For home servers: explicitly select IPv4, IPv6 or both; alternatively keep an existing updater. |
| Host ports (only if taken) | Without a domain, alternative host ports when 80/443 are occupied; see [custom ports](#running-alongside-another-web-server-custom-ports). |
| Admin email | The user who registers with this address receives admin rights. |
| SMTP (recommended) | Registration sends a confirmation email — without SMTP new users cannot finish registering. |
| Maximum number of users | `GT_ALLOWED_USERS`, default 20. |

Database passwords and the JWT secret are generated automatically and stored in
`.env` (readable only by your user). **Jasypt encryption is not needed** — the
Docker setup passes secrets as environment variables.

One value still matters: `JASYPT_ENCRYPTOR_PASSWORD` encrypts what the application must read back from the database,
the API keys of data providers and the secrets of the authenticator apps users enable as second factor. Without an
entry in `.env`, `docker-compose.yml` uses the literal `not-used`, which only prevents casual reading of those columns.
Set your own value in `.env` before the first user enables an authenticator app. Changing it later makes the stored
secrets unreadable: affected users sign in with a recovery code, disable the authenticator app with a second one and
set it up again.

## macOS and Windows (Docker Desktop)

Grafioschtrader is built for continuous operation: the daily price, dividend,
standing-order and holding jobs run at fixed times, alarms are evaluated every
five minutes, and GTNet peers expect an instance that is always reachable. A Mac
or a PC that sleeps, shuts down or leaves the network does not meet that. Docker
Desktop is therefore a way **to try Grafioschtrader with your own data**, or to
run it for yourself on a computer that is on most days. **For permanent use, a
Raspberry Pi or another small Linux host with `bootstrap.sh` is recommended**,
used from the Mac or PC through the browser.

A Docker Desktop installation runs the same containers as a Linux host, but:

| Not offered | Reason |
|---|---|
| Public domain, Let's Encrypt, DuckDNS | Needs ports 80/443 on a machine that is reachable around the clock |
| Access from other devices in the network | The ports are published on `127.0.0.1` only |
| GTNet | Peers cannot reach `localhost`, and the instance is not always online |
| MCP for AI assistants | Needs HTTPS |
| Alarms while the computer sleeps | A five-minute scan that falls into sleep is not repeated |
| Guaranteed daily runs | A daily job missed during sleep or shutdown is made up once within 24 hours; a longer gap is closed by the next regular run |

### Setup

Install [Docker Desktop](https://docs.docker.com/desktop/) and start it. Enable
*Start Docker Desktop when you sign in* (Settings → General), so that
Grafioschtrader comes back with your computer.

**macOS**, in Terminal:

```bash
curl -fsSLo /tmp/gt-desktop-setup.sh https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.sh && bash /tmp/gt-desktop-setup.sh
```

**Windows**, in PowerShell:

```powershell
irm https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.ps1 | iex
```

or in two steps, if you want to read the script before running it:

```powershell
$f = "$env:TEMP\gt-desktop-setup.ps1"
irm https://raw.githubusercontent.com/grafioschtrader/grafioschtrader/master/docker/desktop-setup.ps1 -OutFile $f
powershell -NoProfile -ExecutionPolicy Bypass -File $f
```

The Windows setup needs Git Bash from [Git for Windows](https://git-scm.com/download/win)
and offers to install it with `winget` when it is missing. No WSL distribution
is needed.

The setup downloads the newest release into `~/Grafioschtrader` (on Windows
`%USERPROFILE%\Grafioschtrader`; set `GT_HOME` for another folder), checks that
its images are published, and runs `install.sh`. It does not ask for a domain. It
asks for:

| Question | Meaning |
|----------|---------|
| Port (only if 80 is taken) | The port of `http://localhost:<port>/grafioschtrader/` |
| Admin email | The user who registers with this address receives admin rights |
| Mail | **Local mailbox** (Mailpit, `http://localhost:8025/`) or an SMTP server |
| Maximum number of users | Default `1`: the first account that confirms its registration takes the place, so register first with the admin address |

Only one installation per Docker Desktop is possible. The installation pins the
release number in `GT_VERSION`; it never follows `latest`.

### Launchers

In the `docker` folder of the installation, a double click runs:

| Purpose | macOS | Windows |
|---|---|---|
| Update to the newest release | `Update.command` | `update.cmd` |
| Backup | `Backup.command` | `backup.cmd` |
| Restore a backup | `Restore.command` | `restore.cmd` |
| Uninstall | `Uninstall.command` | `uninstall.cmd` |

An update while the images of the new release are still being built (for about
half an hour after a release is published) changes nothing and leaves
Grafioschtrader running. Uninstall asks whether the data should be deleted too.

### Removing Grafioschtrader completely

The Uninstall launcher removes the containers. Answer `y` to its question and
type `DELETE` to delete the database and the local mailbox as well; no backup is
made first. Either way, the downloaded images and the installation folder stay.
The folder holds `.env`, `config/` and the backup sets in `docker/backups/`,
which contain the passwords of the installation: copy the sets to another device
first if you want to keep them. Then remove the images and the folder.

**macOS**, in Terminal:

```bash
docker image ls --format '{{.Repository}}:{{.Tag}}' \
  | grep -E '^(ghcr\.io/grafioschtrader/|mariadb:|axllent/mailpit:)' | xargs docker image rm
rm -rf ~/Grafioschtrader
```

**Windows**, in PowerShell:

```powershell
docker image ls --format "{{.Repository}}:{{.Tag}}" |
  Where-Object { $_ -match '^(ghcr\.io/grafioschtrader/|mariadb:|axllent/mailpit:)' } |
  ForEach-Object { docker image rm $_ }
Remove-Item -Recurse -Force "$env:USERPROFILE\Grafioschtrader"
```

Leave out `mariadb` and `axllent/mailpit` if other projects use them; Docker
refuses to remove an image that a container still uses. With `GT_HOME` set at
setup, delete that folder instead. Docker Desktop and Git for Windows stay
installed; uninstall them like any other program if you no longer need them.

### Data, backups and the mailbox

- **Your data lives inside Docker Desktop**, in its Docker volumes. *Reset to
  factory defaults*, *Clean / Purge data* and uninstalling Docker Desktop delete
  it. Backup sets are written to `docker/backups/` in the installation folder on
  your computer and survive that, but not the loss of the computer: copy them to
  another device. A restore needs an installation of the same release; install
  afresh with the setup command, then load the set with the Restore launcher.
- **Mailpit** keeps registration, password-reset and alarm mails in a volume of
  its own; they survive a restart but are not part of a backup set. Every user of
  the computer can open `http://localhost:8025/`. Switching to SMTP and back with
  `bash install.sh` keeps the earlier messages.
- **Passkeys** work on `http://localhost:<port>/grafioschtrader/`, not on
  `http://127.0.0.1:…`. The installer points the public address of the instance
  (password-reset links, passkeys) at `localhost`.
- **Memory.** The containers get the memory of the Docker Desktop virtual
  machine, not the RAM of the computer. Below 3 GB the installer warns. On macOS
  raise it under Settings → Resources → Memory. On Windows with the WSL 2 backend
  set `memory=` in section `[wsl2]` of `%UserProfile%\.wslconfig`; this limit
  applies to every WSL distribution of your user and takes effect after
  `wsl --shutdown`.
- **Daily schedule.** The morning chain of price and dividend downloads starts
  between 09:00 and 10:53 local time instead of at dawn. The times are stored in
  UTC, so after a change between summer and winter time they run one hour
  earlier or later in local time.
- **Access on Windows.** The installation folder inherits the access rights of
  your user profile, which other non-administrator users cannot read. A `GT_HOME`
  outside the profile carries the rights of its location.

### Supported systems

| System | State |
|---|---|
| Windows 11, WSL 2 backend | Supported; the scripts are tested in Git Bash by CI on every change |
| macOS on Apple Silicon | Supported; the scripts are tested with the system bash 3.2 by CI on every change |
| Intel Macs, Windows 10 | Expected to work, untested |
| OrbStack, Colima, Rancher Desktop | Not tested |

The operating-system versions are those Docker supports for Docker Desktop
([Mac](https://docs.docker.com/desktop/setup/install/mac-install/),
[Windows](https://docs.docker.com/desktop/setup/install/windows-install/)).
Docker Desktop has its own
[subscription terms](https://docs.docker.com/subscription/desktop-license/).

## The two operating modes

### Local network only (no domain)

`GT_SITE_ADDRESS=:80` (the default). Grafioschtrader is reachable at
`http://<host-ip>/grafioschtrader/`. No certificates, nothing exposed to the
internet.

### Internet-reachable with automatic HTTPS

Set a domain, e.g. `GT_SITE_ADDRESS=myhost.duckdns.org`. Caddy obtains and
renews a free Let's Encrypt certificate automatically. Requirements:

1. The domain's A and/or AAAA records resolve to addresses through which this
   server is reachable. Remove stale records, especially after reinstalling the host.
2. **TCP ports 80 and 443 must reach the Docker host.** With IPv4 this normally
   means router port forwarding (NAT); with IPv6, allow incoming traffic in the
   router's IPv6 firewall to the **host's** public IPv6 address, not the router's.
   HTTP requests are redirected to HTTPS; Caddy uses these ports for certificate
   validation. IPv6-only access works without incoming public IPv4 or IPv4 NAT.

With a domain alone, `http://<host-ip>/` is redirected to `https://<host-ip>/`,
for which there is no certificate, so the LAN address stops working. `install.sh`
therefore asks for a LAN address (default: the first private address of the host's
own interfaces, never a Docker bridge; `-`, the default without a private address,
for none) and adds it as a second, plain
HTTP site, as the classic installation does:
`GT_SITE_ADDRESS="myhost.duckdns.org, http://192.168.1.20"`. Requests to that
address are unencrypted, including the login; the domain keeps HTTPS.

### Home server with DuckDNS (e.g. Raspberry Pi)

1. Create a free account at [duckdns.org](https://www.duckdns.org) and add a
   subdomain (e.g. `myhost` → `myhost.duckdns.org`). Note your token.
2. Run `bash install.sh`, enter `myhost.duckdns.org` as domain and choose whether
   to run an updater here. If enabled, explicitly select **IPv4/NAT**, **IPv6
   only** (for example DS-Lite), or **both**. There is no default selection.
3. Forward TCP 80/443 for IPv4, or allow TCP 80/443 to the Pi in the router's
   IPv6 firewall. For both, configure both paths.

The selection is saved as `DUCKDNS_UPDATE_IP=ipv4`, `ipv6` or `both` in `.env`.
The updater uses the Linux host network so IPv6 detection sees the host's
outgoing public address. Like the [LinuxServer DuckDNS
image](https://docs.linuxserver.io/images/docker-duckdns/), it queries Cloudflare
for address detection. Use a stable IPv6 address and keep the router allowance
aligned with that address, including after a prefix change. Multiple uplinks,
VPNs and temporary IPv6 addresses can make the outgoing address differ from the
one allowed by the router; an existing router/updater may be preferable there.

IPv6 mode sends only an IPv6 update. If detection fails, it sends **no update**;
it never falls back to IPv4. The mounted `duckdns-update.sh` supplies this check
while retaining the image's startup and periodic scheduling. Selecting one
address family does **not** delete an existing record of the other family.
Clean up obsolete A/AAAA records separately in DuckDNS: a wrong record can
prevent access or certificate validation even when the other family works.

The selection takes effect only through a `docker-compose.yml` that mounts
`duckdns-update.sh` and passes `UPDATE_IP` to it; an older file runs the image's
own updater, which always sends the IPv4 address. `install.sh` and `update.sh`
therefore check `docker compose config duckdns` and refuse to start the stack
when the file does not hand the selected family on.

**Existing installations:** after obtaining these deployment files, rerun
`bash install.sh` and keep the existing configuration. If the updater is enabled
but has no address-family setting, the installer asks for it and preserves the
other settings. Alternatively add `DUCKDNS_UPDATE_IP=ipv6` (or `ipv4` / `both`)
to `.env`, then run `docker compose up -d duckdns`. Until a valid mode is set,
the new updater refuses DNS updates rather than assuming IPv4.

**Already have a DuckDNS domain that's kept updated (router / existing updater)?**
You don't need a second domain. Enter your existing domain (e.g.
`gt8p.duckdns.org`) at the Domain prompt, answer **No** to "Run a DuckDNS updater
here?" (a second updater would fight the first over the same record), and allow
TCP 80/443 to this host via IPv4 forwarding and/or the IPv6 firewall as above.
Caddy still obtains the Let's Encrypt certificate
for the reused domain.

Other dynamic DNS providers work too: set up their update client yourself
(often built into the router) and just use the domain in `install.sh`.

### Running alongside another web server (custom ports)

If ports 80/443 are already taken on the host (an existing nginx/Apache/Caddy,
Home Assistant, another reverse proxy, …), `install.sh` detects the conflict:

- **With a domain** it stops and asks you to free 80/443 first — automatic
  Let's Encrypt HTTPS only works on the standard ports.
- **Without a domain** (local HTTP) it offers to publish Grafioschtrader on
  different host ports instead (e.g. `8080`). You can also set these directly
  in `.env`:

  ```properties
  GT_SITE_ADDRESS=:80        # local HTTP inside the container
  GT_HTTP_PORT=8080          # published on the host -> http://<host>:8080/grafioschtrader/
  GT_HTTPS_PORT=8443         # just needs to be free; unused in local mode
  ```

To keep the other web server terminating TLS on 80/443 and have it reverse-proxy
to Grafioschtrader, point it at `http://127.0.0.1:${GT_HTTP_PORT}` and leave GT
in local-HTTP mode. If that server forwards only selected paths, it must also forward
`/.well-known/oauth-protected-resource` and `/.well-known/oauth-authorization-server`
for AI assistants that sign in with OAuth (see below).

### Client addresses and login lockout

Caddy and the backend share a dedicated `proxy` network. Caddy has the fixed
address `172.30.231.2`; Compose passes it to the backend through
`G_SECURITY_LOGIN_TRUSTEDPROXIES` (`g.security.login.trusted-proxies`). Only
that address and loopback may supply forwarding information for login lockout.
Caddy replaces client-supplied `X-Forwarded-For` headers, so failed logins are
counted separately for each client. The backend also stays on the `default`
network to reach MariaDB; MariaDB and DuckDNS do not join the proxy network.

If `172.30.231.0/24` overlaps an existing LAN, VPN or Docker network, set
`GT_PROXY_NETWORK_PREFIX` in `.env` to another private three-octet prefix, for
example `172.30.235`. Compose derives the `/24` subnet, Caddy's `.2` address and
the backend trust list from it. Dynamic peers use the upper `/25`, so they cannot
claim Caddy's address while it is stopped. Changing an existing proxy
network's subnet requires `docker compose down` followed by `docker compose up -d`.
Do not add `--volumes`: the database and Caddy certificate volumes must survive.

**Upgrading:** deliver this Compose configuration together with the backend
login trust change. Updating only the backend image with an older Compose file
would count every client under Caddy's address, making one client's failed
logins block all clients. The normal `update.sh` refreshes deployment files;
users of `--skip-files` or a custom Compose file must apply the network and
trust settings themselves before starting the new backend.

For a manually managed reverse proxy, set `g.security.login.trusted-proxies`
in `application-production.properties` to its actual peer IP address, retaining
any required loopback proxies. The value accepts comma-separated literal IPv4
and IPv6 addresses, not hostnames or CIDR ranges. Keep
`server.request.header.forwarded.strategy=none` so login checks see the real peer before
interpreting forwarding headers. An edge proxy must overwrite client-provided
headers; explicitly list every trusted hop when using a proxy chain.

### AI assistants (MCP)

Users can let an AI assistant such as Claude Code read their portfolios through the MCP server at
`https://<domain>/api/mcp`. The image contains it, but it stays closed until the administrator opens it in
*Administration → Global settings*, without a restart:

| Global parameter | Value |
|---|---|
| `gt.mcp.use` | `1` opens the server, `0` closes it and refuses every token at once |
| `g.public.base.url` | the public address, e.g. `https://myhost.duckdns.org`; `none` offers personal tokens only |

Each user then creates a token under *Settings → AI assistants (MCP)*, visible after the next login; the dialog shows
the endpoint and a configuration example built from `g.public.base.url`.

Clients that cannot send a fixed header, such as a ChatGPT connector, sign in through OAuth instead: they are given
only the endpoint URL, discover the authorization server from the two documents under
`/.well-known/oauth-protected-resource/…` and `/.well-known/oauth-authorization-server`, which the Caddyfile forwards
to the backend, and send the user to a consent page of Grafioschtrader. The authorized applications appear in the same
dialog and can be revoked there. OAuth needs `g.public.base.url`; with `none` only personal tokens work.
An installation updated from a version before 0.39.0 receives the two routes with the new web image, because the
Caddyfile is part of it; nothing has to be changed on the host.

A token lives up to a year, so the backend accepts it only when the client's connection was encrypted. It believes
the `X-Forwarded-Proto` header only from the proxies in `G_SECURITY_LOGIN_TRUSTEDPROXIES`, which is Caddy. In local
HTTP mode (`GT_SITE_ADDRESS=:80`) Caddy forwards `http`, and every MCP request is refused with 403. Behind another web
server that terminates TLS and forwards to Caddy, Caddy replaces that server's `X-Forwarded-Proto` with `http` unless
it trusts it; for that case add `servers { trusted_proxies static <address> }` to the global options block at the
top of the Caddyfile.

### IPv6 for the containers

Docker's project network carries IPv4 only, so without further setup the
backend has no IPv6 address and no route into the IPv6 internet. Incoming
traffic does not care — it arrives on the host and is published into the
container either way — which is why most installations never notice. Two
things do notice: a domain with an `AAAA` record but no `A` record, which the
backend then cannot reach although it is its own (creating the first GTNet
entry fails with `Network is unreachable: myhost.duckdns.org/[2a02:...]:443`),
and GTNet peers that are reachable over IPv6 only.

**`install.sh` and `update.sh` take care of this.** When the host has an IPv6
default route, they write a `docker-compose.override.yml` that switches IPv6
on for the project network, and stop the stack once so that compose can
recreate the network:

```yaml
networks:
  default:
    enable_ipv6: true
```

Docker 27 and newer does the rest by itself: it allocates a Unique Local
Address prefix, masquerades it onto the host's global address — exactly the
address your domain resolves to, so peers see you under the address they also
reach you at — and switches `net.ipv6.conf.all.forwarding` on. The scripts never
touch the host's `sysctl` settings. They leave the containers IPv4-only, with a
warning, when

- a `docker-compose.override.yml` already exists without `enable_ipv6` — it is
  yours and is never edited; add the three lines above to it yourself;
- Docker is older than 27;
- the kernel processes router advertisements itself (`accept_ra = 1` on the
  uplink and a default route `proto ra`). Forwarding makes such a kernel ignore
  RAs, and the host loses the route and the address it learned from them —
  usually noticed only after the next reboot. Add
  `net.ipv6.conf.<uplink>.accept_ra = 2` to a file in `/etc/sysctl.d/`, apply it
  with `sudo sysctl --system` and rerun `./update.sh`. NetworkManager and
  systemd-networkd normally handle RAs in userspace and leave the kernel's
  `accept_ra` at `0`. A NetworkManager connection with `ipv6.method=ignore` leaves
  them to the kernel instead. Raspberry Pi OS is affected this way over WLAN when
  the image was written with Raspberry Pi Imager, because Imager's network
  configuration sets no IPv6 mode for `wlan0`.

`GT_CONTAINER_IPV6=off` in `.env` keeps the containers IPv4-only. To undo the
change, set `GT_CONTAINER_IPV6=off` in `.env` — otherwise the next `update.sh`
writes the file again — delete the override file and run
`docker compose down && docker compose up -d`.

Confirm that the container really has IPv6 and reaches your own domain through
it:

```bash
docker compose exec backend curl -s -6 -m 15 https://ifconfig.co
docker compose exec backend curl -s -m 15 -o /dev/null \
  -w 'http=%{http_code} via %{remote_ip}\n' https://myhost.duckdns.org/api/actuator/info
```

The first command should print the host's global IPv6 address, the second
`http=200` via that same address.

## Everyday operations

All commands from the `docker/` directory.

```bash
docker compose ps                  # status + health of all services
docker compose logs -f backend     # backend log (migrations, errors)
docker compose down                # stop (data is kept in Docker volumes)
docker compose up -d               # start / apply .env changes
```

### Uninstall

Run the helper from the installation you want to remove:

```bash
bash uninstall.sh --dry-run  # show the target services and command
bash uninstall.sh            # remove containers and networks; keep data
bash uninstall.sh --purge    # also delete database and Caddy volumes after confirmation
```

The default removes all project containers, including DuckDNS even when its
profile is no longer enabled, and orphaned containers from the same Compose
project. Database and certificate volumes remain, so `docker compose up -d`
can start the installation again.

`--purge` permanently removes the Compose-managed volumes, including the
database, HTTPS certificates and Caddy state. It asks you to type `DELETE`
before removing anything. Take a backup first if you may need the data; the
uninstaller does not create one. For unattended removal, `--purge --yes`
explicitly confirms deletion. `--purge --dry-run` only previews it. The helper
also works after the containers have already been removed.

Docker Engine, downloaded images, the checkout, `.env`, `config/`, backups,
external volumes and bind-mounted host files are kept in both modes. This is
not a secure erase of all copies of your data. DNS records and router rules
also remain; disabling the updater does not delete a DuckDNS domain. Keep the
original Compose files and `.env` until removal is complete.

### Update to a new release

```bash
./update.sh 0.40.7.1   # or: ./update.sh latest
```

`update.sh` does the whole update: it brings the deployment files to the target
release, writes a backup set of the database, `.env` and `config/` (see
[Backup and restore](#backup-and-restore)), migrates renamed
configuration keys when a release needs it, fetches
the new images — pulling the published ones, or building them from source with
`--build` — restarts the stack and waits until the database migrations have
finished, then reports the resulting schema version. Run it from the `docker/`
directory; without arguments it updates to the version already set in `.env`.

**Deployment files.** A new image does not change the files on the host, so a
release that changes `docker-compose.yml` — a renamed container variable, a new
health check — would never arrive. `update.sh` therefore first fetches the files
of the target release (`docker/` and the two helpers `gt_to_g_rename.sh` and
`gtcronrandom.sh` in `util/shellscripts/`) from the release tag and replaces
every file that is still the one a release delivered. The replaced files are
saved in `gt-deployment-<date>.tar.gz` first, and `.gt-deployment.sha256`
records what was delivered, so the next update can tell a delivered file from
one you edited. `.env`, `config/` and the Docker volumes are never touched. If
`update.sh` itself changes, the new version takes over and repeats the run.

In a git checkout a file that is still exactly the checkout's counts as
delivered, too. A checkout **newer** than the target release — `install.sh` run
from `master`, for example — keeps its deployment files: replacing them would
bring back older ones and undo fixes. The images are still updated; the files
follow the checkout (`git -C .. pull --ff-only`). A shallow clone (`git clone
--depth 1`) has no history, so `update.sh` asks the GitHub API how the two
commits relate; if that is not possible, for example for a commit GitHub does
not know, the update stops before anything is changed (`--skip-files` updates the
images alone).

A file you edited on the host is handled like this:

| Your edit | The release | Result |
|-----------|-------------|--------|
| edited | leaves the file unchanged | your edit is kept |
| edited | changes the file | the update **stops before anything is changed** and lists the file |

In the second case move your change to `.env` or `config/` if you can — those
survive every update — and run `./update.sh <version> --replace-modified`: the
listed files are replaced by the release version, your edited copies are in the
`gt-deployment-*.tar.gz` backup. `--skip-files` leaves all deployment files
alone and updates the images only.

**Once, on installations of 0.37.1 or older:** their `update.sh` does not refresh
itself yet. Fetch the new `update.sh` by hand together with `gt-portable.sh`,
which it needs since 0.40.7, then update as usual:

```bash
git -C .. fetch --depth 1 origin tag V0.40.7.1
git -C .. checkout V0.40.7.1 -- docker/update.sh docker/gt-portable.sh
./update.sh 0.40.7.1
```

Newer installations need none of this: their `update.sh` fetches the deployment
files of the release itself.

A release may rename a setting, for example when a key moves from the
application prefix `gt.` to the library prefix `g.`. Since `config/` lives on
the host and is never touched by an image update, `update.sh` rewrites the
affected keys in `config/application-production.properties` itself. It only does
so once `docker-compose.yml` shows that the installation has been updated to the
release in question, and it stops before pulling anything if it finds both the
old and the new spelling of a key — decide which value should win, remove the
other, and run the update again. The backup set `backups/pre-<version>-*`
written before the change holds the previous state.

`update.sh` also gives the installation its own daily download times if it still
runs on the delivered defaults — see *Changing settings* below. An installation
whose times you have already adjusted is left alone.

If the images have to be built instead of pulled, update the source first —
`update.sh` builds what is checked out next to it and refuses to mislabel an
older release with a new version number:

```bash
git -C .. fetch --depth 1 origin master && git -C .. reset --hard FETCH_HEAD
./update.sh 0.40.7.1 --build
```

The same thing by hand:

```bash
# 1. Back up first — migrations cannot be undone
bash backup.sh

# 2. Only when GT_VERSION pins a version: set the new one in .env
#    (with GT_VERSION=latest, skip this step)
sed -i 's/^GT_VERSION=.*/GT_VERSION=0.40.7.1/' .env

# 3. Fetch the new images and restart
docker compose pull
docker compose up -d

# 4. Watch the database migrations complete
docker compose logs -f backend
```

Database migrations run automatically on startup, so the backend can stay in
`starting` for a while after a release with many migrations. `GT_VERSION=latest`
(the installer's default) tracks the newest release; set `GT_VERSION=0.40.7.1` to
pin an exact version, which is worth doing if you want an update to be a
deliberate, reversible step.

To go back, set the previous `GT_VERSION` and run `docker compose up -d` — but
note that the *database* is not rolled back with it, so an actual downgrade also
means loading the backup set written before the update with `restore.sh` (see
[Backup and restore](#backup-and-restore)).

### Backup and restore

```bash
bash backup.sh              # writes backups/manual-YYYY-MM-DD-HHMMSS
bash backup.sh --keep 5     # then keeps only the newest five manual sets (default 10)
bash restore.sh backups/manual-2026-12-06-142233
```

A **backup set** is a folder under `docker/backups/`:

| File | Content |
|---|---|
| `database.sql.gz` | `mariadb-dump --single-transaction --routines --events`, checked for readability and tables |
| `env` | Copy of `.env`, with the passwords that match the database volume |
| `config/` | Copy of `config/` (schedule, `application-production.properties`, own Java truststore) |
| `VERSION` | Image tag of the running backend and highest database migration |

`backup.sh` writes `manual-*` sets, `update.sh` writes a `pre-<version>-*` set
before every update, and `restore.sh` a `pre-restore-*` set before it changes
anything. `--keep` deletes only older `manual-*` sets, and only after the new
set is complete; the other sets stay until you delete them. A set is assembled in
a `backups/.incomplete-*` folder and receives its final name only when it is
complete, so an interrupted backup never leaves a set that looks valid. The sets
contain the passwords of the installation and are readable only by your user.
Copy them to another device.

`restore.sh` replaces the whole database with the one in the set. It loads only
a set of the release the installation runs, and names the update to run first
otherwise: an older dump in a newer schema leaves the newer tables behind, and a
newer dump cannot run on older code. It asks before it takes over
`JASYPT_ENCRYPTOR_PASSWORD` (without the matching value the stored data provider
API keys and authenticator secrets are unreadable), `JWT_SECRET` (a different
value only signs everyone out) and `config/` from the set. The database
passwords stay those of the current `.env`, because they belong to the database
volume. Then it stops the application, recreates the database with the
privileges of both accounts, loads the dump as `root`, rebuilds the InnoDB
statistics (`mariadb-check -a`, MDEV-28327) and starts the stack again. To move
an installation to a new host, install the same release there, copy the set
into its `docker/backups/` and run `restore.sh`.

Installations older than these scripts kept loose files next to `update.sh`
(`gt-backup-*.sql.gz`, `gt-env-*.bak`, `gt-config-*.bak`). They stay where they
are. Such a dump is loaded with the steps of the import below, the dump
(`gunzip -c gt-backup-….sql.gz | docker compose exec -T mariadb …`) taking the
place of `gt_ddl.sql` and `gt_data.sql`, without step 5.

### Import personal data from another instance

Grafioschtrader can hand you your own data back as a file, so that you can leave
a shared instance and carry on by yourself. What the export contains, and what it
deliberately leaves out, is described under *Export personal data* in the
[user manual](https://grafioschtrader.github.io/gt-user-manual/en/intro/settings/).
Bringing such an export into a Docker installation is the one operation that
differs noticeably from the classic one, because the database lives in a
container and there is no `mysql` command and no systemd service to work with.

**The export itself needs nothing special.** It is an ordinary browser download,
not a file produced on the server: log in, choose the export entry in the user
menu and save `gtPersonalData.zip`. Nothing has to be mounted, and the archive
never touches the container. Inside it are `gt_ddl.sql` (the empty schema),
`gt_data.sql` (your data) and `broken_history_connectors.txt` (a report).

**The import replaces the entire database**, so it belongs on a fresh
installation — one you have just set up with `install.sh` and into which you have
not yet entered anything. Whatever this instance already holds is lost. The
target must also run the **same release as the source instance or a newer one**;
an export from a newer instance cannot be imported into an older one, which with
the default `GT_VERSION=latest` is never a concern.

```bash
cd grafioschtrader/docker
source .env
DB_NAME="${DB_NAME:-grafioschtrader}"   # install.sh does not write these two
DB_USER="${DB_USER:-grafioschtrader}"
unzip gtPersonalData.zip                # gt_ddl.sql, gt_data.sql, broken_history_connectors.txt

# 1. Stop the application, leave the database running
docker compose stop backend web

# 2. Replace the database and restore the privileges of both accounts
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" <<SQL
DROP DATABASE IF EXISTS \`$DB_NAME\`;
CREATE DATABASE \`$DB_NAME\`;
GRANT ALL PRIVILEGES ON \`$DB_NAME\`.* TO '$DB_USER'@'%';
GRANT ALL PRIVILEGES ON \`$DB_NAME\`.* TO 'grafioschtrader'@'localhost';
SQL

# 3. The schema first, then the data
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" \
  --default-character-set=utf8mb4 "$DB_NAME" < gt_ddl.sql
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" \
  --default-character-set=utf8mb4 "$DB_NAME" < gt_data.sql

# 4. MariaDB-InnoDB has a bug, see MDEV-28327 — rebuild the statistics
docker compose exec -T mariadb mariadb-check -uroot -p"$DB_ROOT_PASSWORD" -a "$DB_NAME"

# 5. Clear the pointer to the source instance's own GTNet entry — see below
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" "$DB_NAME" \
  -e "UPDATE globalparameters SET property_int = NULL WHERE property_name = 'g.gnet.my.entry.id'"

# 6. Start the application again and watch it come up
docker compose up -d
docker compose logs -f backend
```

Two details in there are easy to get wrong. `-T` is not optional: without it
`docker compose exec` allocates a pseudo-TTY and the SQL piped into it arrives
mangled. And the scripts are fed in as `root` because `gt_ddl.sql` creates
triggers and stored procedures owned by `grafioschtrader@localhost` — that
account exists because `mariadb-init/10-gt-definer.sh` created it when the
database volume was first initialized.

An export written by a source instance older than 0.36.9 stops on
`ERROR 1452 … FK_Tenant_GtImportPlatform`, because `gt_data.sql` inserted the
`tenant` row before the import platform it points to. Newer exports switch the
foreign-key checks off themselves; an older file is loaded by prepending that
switch to it, and the aborted attempt is discarded by repeating step 2 first:

```bash
sed -i '1i SET FOREIGN_KEY_CHECKS=0;' gt_data.sql
docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" \
  --default-character-set=utf8mb4 "$DB_NAME" < gt_data.sql
```

**The export carries the whole `globalparameters` table**, including values that
described the *source* instance. Most of them are harmless, but
`g.gnet.my.entry.id` is not: it names the source instance's own GTNet entry,
while the `g_net` tables are not exported at all, so after the import it points
at a row that does not exist. GTNet then reports itself as configured and every
access to the own entry fails with `My GTNet entry not found with ID: …`. `NULL`
is the fresh-install state — GTNet simply waits until an own entry is created —
which is what step 5 above restores.

**You log in with the credentials of the source instance.** The export carries
your user account and gives it administrator rights in the new instance, so you
do not register again, and `ADMIN_EMAIL` in `.env` — which only decides who
becomes administrator upon *registration* — does not have to match.

The first start then does the rest by itself, and takes its time doing so. The
database migrations of any newer release are applied, your holdings are
recalculated from the transactions, and a few minutes later the connectors begin
fetching the historical prices that were deliberately left out of the export. The
backend therefore stays `starting` for a while and the price history fills in over
the following minutes rather than at once.

Once the instance is running, its own backups are made as described under
[Backup and restore](#backup-and-restore).

### Changing settings

Two files, two purposes:

| File | Contains | Apply with |
|------|----------|-----------|
| `.env` | Infrastructure: database, domain/TLS, mail/SMTP, admin email, memory sizing | `docker compose up -d` |
| `config/application-production.properties` | Grafioschtrader behavior: scheduled task times, logging levels, upload limits, … | `docker compose restart backend` |

Relevant `.env` keys are documented in [`.env.example`](.env.example),
including memory-tuning values for 2/4/8 GB hosts (`JAVA_OPTS`,
`DB_INNODB_BUFFER_POOL_SIZE`).

[`config/application-production.properties`](config/application-production.properties) is
mounted into the backend container and can override any property of the
built-in
[`application.properties`](../backend/grafioschtrader-server/src/main/resources/application.properties) —
for example the end-of-day price update time:

```properties
# Run the EOD price update at 22:30 UTC instead of the default 05:54 UTC
gt.eod.cron.quotation=0 30 22 * * ?
```

All scheduled-task times are interpreted in **UTC**. The file lives on your
machine and survives image updates — the same role
`application-production.properties` plays in the classic installation.

**The daily download times are set for you.** The end-of-day price and the
dividend job fetch from free, public data providers, and every installation is
delivered with the same default times — unchanged, all Grafioschtrader instances
world-wide would query those providers in the same minute. `install.sh` and
`update.sh` therefore run
[`gtcronrandom.sh`](../util/shellscripts/gtcronrandom.sh), which draws one random
slot between 05:00 and 08:00 of **this host's** local time and writes the whole
morning chain — `gt.eod.cron.quotation`, `gt.dividend.update.data`,
`gt.standing.order.execution`, `gt.check.inactive.dividend`,
`gt.hold.consistency.check` and `gt.hold.daily.total.update` — into the file as UTC
times, keeping their order and spacing. It only does so while all six are still at
their defaults: as soon as you change one of them the automatic adjustment stops
for good and the schedule is yours. `GT_CRON_RANDOMIZE=off ./update.sh` switches it off, and the script can
be run by hand with `--dry-run` to see what it would write.
Exception: settings that docker-compose supplies as environment variables
(database, mail, JWT, admin email) cannot be overridden here, because
environment variables always take precedence in Spring Boot; change those in
`.env`. Alternatively, any Spring property can also be set as an environment
variable in a `docker-compose.override.yml`
(e.g. `GT_EOD_CRON_QUOTATION=0 30 22 * * ?`).

### Memory and storage on Raspberry Pi and SBC hosts

The [installation guide for Raspberry Pi 4 or
5](https://github.com/grafioschtrader/grafioschtrader/wiki/Installation-on-Raspberry-Pi-4-or-5)
describes Java, MariaDB, swap and storage tuning for the classic installation.
The same resource limits apply to Docker, but the files and restart commands are
different because Java and MariaDB run inside containers.

`install.sh` reads the host's total RAM once and writes these presets to `.env`:

| Host RAM | `JAVA_OPTS` for the backend | `DB_INNODB_BUFFER_POOL_SIZE` |
|----------|-----------------------------|------------------------------|
| About 2 GB | `-Xms128m -Xmx896m` | `384M` |
| About 4 GB | `-Xms256m -Xmx1792m` | `1G` |
| 8 GB or more | `-Xms512m -Xmx2048m` | `2G` |

Edit these two `.env` values if GT must share the host with other applications,
or after the host's RAM has changed. Apply them by recreating the affected
containers:

```bash
docker compose up -d --force-recreate mariadb backend
```

The host's `/etc/mysql/my.cnf` does **not** configure the MariaDB container.
For additional MariaDB settings, create `mariadb-config/99-local.cnf` next to
`docker-compose.yml`, for example:

```ini
[mariadb]
tmp_table_size=64M
max_heap_table_size=64M
innodb_lock_wait_timeout=100
```

Then mount it with a `docker-compose.override.yml` in the same directory:

```yaml
services:
  mariadb:
    volumes:
      - ./mariadb-config/99-local.cnf:/etc/mysql/conf.d/99-local.cnf:ro
```

Recreate `mariadb` and `backend` with the command above. Keep
`innodb_buffer_pool_size` in `.env`: the compose command-line option deliberately
takes precedence over a value in the custom file. Set `tmp_table_size` and
`max_heap_table_size` together because MariaDB uses the lower value as the
limit, and remember that this memory can be consumed per connection. Start with
conservative values and measure before increasing them. Other settings from the
classic guide, especially the query cache, are version- and workload-dependent
and should not be copied into the MariaDB 11.4 container without verification.

Swap remains a setting of the Docker **host**, not of an individual container.
It may help a low-memory Raspberry Pi finish a local Angular image build, but
pulling the published images avoids that roughly 4 GB build requirement and is
normally preferable. Heavy swapping during normal operation makes GT slow and
increases writes to a microSD card.

The `db_data` volume follows Docker's data-root. For a new installation on an
SSD or NVMe host, place Docker's data-root there before installing, or define a
deliberate bind-backed replacement for that volume. Moving an existing database
volume is a migration: take and verify a database backup first, then restore it
at the new location rather than copying files from a running MariaDB container.
The log-size limit under [Troubleshooting](#troubleshooting) further reduces
writes on microSD installations.

## Building images locally (developers)

Instead of pulling the published images from GHCR:

```bash
docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
```

This builds the backend (Maven, Java 25) and frontend (Angular) inside Docker —
the Angular build needs roughly 4 GB of free RAM.

To customize the Caddy configuration, bind-mount your own file over the baked-in
one:

```yaml
# docker-compose.override.yml
services:
  web:
    volumes:
      - ./Caddyfile:/etc/caddy/Caddyfile:ro
```

## Troubleshooting

- **`docker compose ps` shows backend as `starting` for a long time** — normal
  on first boot: all database migrations run once. Follow with
  `docker compose logs -f backend`.
- **`unauthorized` / `denied` when pulling the images** — the images are pulled
  anonymously; no `docker login` is involved. Reproduce the raw registry error
  with a bare pull, because `install.sh` deliberately hides it behind
  `--ignore-pull-failures` (so one unavailable image doesn't abort the others):

  ```bash
  docker compose pull                                            # shows the real error
  docker pull ghcr.io/grafioschtrader/grafioschtrader-backend:latest
  ```

  Causes, in order of likelihood:
  1. **The GHCR packages are not public.** Freshly published packages are
     private by default, and then *every* tag fails, including older ones. Only
     the project owner can fix this, under
     *[Organization packages](https://github.com/orgs/grafioschtrader/packages) →
     package → Package settings → Change visibility → Public*. Check from any
     machine without Docker:
     ```bash
     curl -s "https://ghcr.io/token?service=ghcr.io&scope=repository:grafioschtrader/grafioschtrader-backend:pull"
     # public -> {"token":"..."} | private -> {"errors":[{"code":"UNAUTHORIZED",...}]}
     ```
  2. **A proxy or firewall intercepts `ghcr.io`** — corporate networks in
     particular. Configure the proxy for the Docker daemon, not just the shell.

  Until the pull works you can build the images from source instead, which is
  what `install.sh` offers when it detects missing images:
  ```bash
  docker compose -f docker-compose.yml -f docker-compose.build.yml up -d --build
  ```
  Note that these local images are tagged exactly like the published ones, so a
  later successful `docker compose pull` replaces them.
- **No HTTPS certificate** — check both A and AAAA records
  (`nslookup myhost.duckdns.org`) and remove any stale addresses. For IPv4,
  forward TCP 80/443; for IPv6, allow them to the host in the router firewall. Caddy
  logs the ACME errors: `docker compose logs web`. If your ISP blocks port 80,
  a DNS-01 challenge is possible but requires a custom Caddy build with the
  DuckDNS DNS plugin (not covered by the standard image).
- **Java rejects a data provider's certificate** — an error such as `PKIX path
  building failed` concerns an *outbound* HTTPS connection from the backend. It
  is unrelated to the certificate that Caddy obtains for incoming browser
  connections. Obtain and inspect the missing X.509 certificate as described in
  the [general problem-solving
  guide](https://github.com/grafioschtrader/grafioschtrader/wiki/Problem-solving),
  then import the local PEM or DER file from the `docker/` directory:

  ```bash
  bash import-java-certificate.sh /path/to/fx-sauder-ubc.crt fx-sauder-ubc
  ```

  Prefer the issuing CA or intermediate certificate over a short-lived server
  certificate, and never import a certificate that you have not verified. On
  its first run the helper copies the backend image's complete standard Java
  truststore to `config/gt-cacerts`; later runs preserve it and add further
  certificates. The generated truststore lives on the host and therefore
  survives container replacement and normal Grafioschtrader updates.

  The helper validates and imports the certificate, but deliberately does not
  change the installation or restart it. Append the following two options
  inside the existing `JAVA_OPTS` value in `.env`, preserving the current
  `-Xms` and `-Xmx` settings. For example:

  ```properties
  JAVA_OPTS="-Xms256m -Xmx1792m -Djavax.net.ssl.trustStore=/config/gt-cacerts -Djavax.net.ssl.trustStorePassword=changeit"
  ```

  Recreate the backend so that Java reads the setting, follow its log, and then
  retry the affected price or currency update:

  ```bash
  docker compose up -d --force-recreate backend
  docker compose logs --since=5m backend
  ```

  Do not work around certificate failures by disabling TLS verification. After
  a major Java runtime upgrade, rebuild `config/gt-cacerts` from the new backend
  image and re-import the locally required certificates; otherwise the copied
  standard CA collection remains frozen at the older Java version. Keep the
  certificate files, move `config/gt-cacerts` to a backup name, and run the
  helper once for each certificate; the first run then takes a fresh copy from
  the upgraded backend. Delete the backup only after the affected connections
  work again.
- **Registration email never arrives** — check the SMTP values in `.env`
  (`MAIL_*`), then `docker compose up -d` and watch
  `docker compose logs -f backend` while registering. Note: port 465 uses
  SSL (`MAIL_SMTP_SSL=true`), port 587 uses STARTTLS (`MAIL_SMTP_STARTTLS=true`).
- **Registration link broken** — the confirmation link is derived from the
  browser's `Referer` header; strict privacy extensions that strip it can break
  registration.
- **GTNet does not recognize this instance's own entry** — the GTNet setup keeps
  showing the red communication-requirement hint after the own entry was saved,
  and the log complains `My GTNet entry not found with ID: …`. Grafioschtrader
  claims an entry as its own by sending a random challenge to the entry's URL and
  checking that the answer comes from the running instance itself. The URL must
  therefore be reachable from inside the backend container; when the domain is
  IPv6-only, the containers need IPv6 (see [IPv6 for the
  containers](#ipv6-for-the-containers)). Once that works, open the entry and
  save it again: as long as an instance has no own entry, every save repeats the
  check. Alternatively set the global parameter `g.gnet.my.entry.id` by
  hand under *Administration → Global settings*, using the id of the own entry —
  the GTNet setup shows it in the tooltip of the URL column, and the database
  answers too:

  ```bash
  docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" "$DB_NAME" \
    -e "SELECT id_g_net, domain_remote_name FROM g_net"
  ```

  Two things follow from this that are easy to run into. The address of an entry
  is write-once, so an entry created with the wrong URL cannot be corrected, only
  deleted and recreated — and deleting it is refused as long as
  `g.gnet.my.entry.id` points at it, so clear the parameter first. And creating
  the very first entry probes the URL *from inside the container*, which needs
  the host to answer its own domain; see [IPv6 for the
  containers](#ipv6-for-the-containers) when that address is IPv6-only.
- **Raspberry Pi SD-card wear** — limit container log size in
  `docker-compose.override.yml`:
  ```yaml
  services:
    backend:
      logging: { driver: local, options: { max-size: 20m, max-file: "3" } }
  ```
- **Scheduled jobs (price updates etc.) run at "odd" times** — all cron
  settings are interpreted in UTC by design; the containers deliberately run
  on UTC. The morning jobs additionally sit on a slot drawn at random for this
  installation, so that not every instance queries the free data providers in
  the same minute; see *Changing settings*.
- **`Access denied; you need SUPER or SET USER privilege` while importing an
  export** — `gt_ddl.sql` creates triggers and stored procedures owned by
  `grafioschtrader@localhost`. Feed the scripts in as `root` as shown under
  *Import personal data from another instance*, and check that the account is
  actually there:
  ```bash
  docker compose exec -T mariadb mariadb -uroot -p"$DB_ROOT_PASSWORD" \
    -e "SELECT user, host FROM mysql.user WHERE user='grafioschtrader'"
  ```
  It is created by `mariadb-init/10-gt-definer.sh` only when the database volume
  is first initialized, so a stack that was not set up with `install.sh` may lack
  it.
- **An imported instance does not start, or the migrations stop at an unknown
  version** — the export came from a *newer* Grafioschtrader than this
  installation. Raise `GT_VERSION` in `.env` (or set it to `latest`), then
  `docker compose up -d` and let the migrations run.
