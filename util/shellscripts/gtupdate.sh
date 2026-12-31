#!/bin/bash

# Absolute path of this script, resolved before the first "cd" below.
# ${BASH_SOURCE[0]} is relative when the script is started as ./gtupdate.sh, while the
# self-update further down runs after two directory changes. Resolving it late made the
# self-update write its copy into the build directory instead of the home directory and
# then re-execute that stray copy - and where the stray copy could not be overwritten,
# the restart repeated forever.
SCRIPT_PATH="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/$(basename "${BASH_SOURCE[0]}")"

# Load environment variables
. ~/gtvar.sh
if [ $? -ne 0 ]; then
  echo "Failed to source ~/gtvar.sh"
  exit 1
fi

# Stop the Grafioschtrader service
sudo systemctl stop grafioschtrader.service

# Navigate to the build directory
cd $builddir

# Manage configuration files
GT_PROF=application.properties
GT_PROF_PROD=application-production.properties
GT_PROF_PATH=grafioschtrader/backend/grafioschtrader-server/src/main/resources
BACKUP_DONE_MARKER="$builddir/.gt_backup_done"

# Backup nur einmal machen (vor git reset) � Marker verhindert Wiederholung beim Neustart
if [ ! -f "$BACKUP_DONE_MARKER" ]; then
    cp $GT_PROF_PATH/$GT_PROF .
    if [ -e $GT_PROF_PATH/$GT_PROF_PROD ]; then
        cp $GT_PROF_PATH/$GT_PROF_PROD .
    fi
    touch "$BACKUP_DONE_MARKER"
else
    echo "Backup bereits vorhanden (Neustart nach Skript-Update erkannt) � �berspringe Backup-Schritt"
fi

# Update repository
cd grafioschtrader/
if ! git remote get-url origin >/dev/null 2>&1; then
    git remote add origin https://github.com/grafioschtrader/grafioschtrader.git
fi

rm -fr frontend
git fetch origin
git reset --hard origin/master

# Check if this script was updated
UPDATED_SCRIPT="$builddir/grafioschtrader/util/shellscripts/$(basename "$SCRIPT_PATH")"

if [ -f "$UPDATED_SCRIPT" ] && ! cmp -s "$SCRIPT_PATH" "$UPDATED_SCRIPT"; then
  # One restart is enough. If the script still differs afterwards, the copy did not take
  # effect and restarting again would loop, stopping the service and deleting frontend/
  # on every pass.
  if [ -n "${GT_SCRIPT_UPDATED:-}" ]; then
    echo "ERROR: $SCRIPT_PATH weicht nach dem Neustart immer noch von $UPDATED_SCRIPT ab."
    echo "Datei von Hand pruefen und ersetzen:"
    ls -l "$SCRIPT_PATH"
    exit 1
  fi
  echo "The script itself has been updated. Restarting..."
  if ! cp "$UPDATED_SCRIPT" "$SCRIPT_PATH"; then
    echo "ERROR: $SCRIPT_PATH konnte nicht aktualisiert werden - Abbruch statt Neustart."
    ls -l "$SCRIPT_PATH"
    exit 1
  fi
  chmod +x "$SCRIPT_PATH"
  GT_SCRIPT_UPDATED=1 exec "$SCRIPT_PATH"
fi

# Copy and execute checkversion.sh
cp $builddir/grafioschtrader/util/shellscripts/checkversion.sh ~/.
cp $builddir/grafioschtrader/util/shellscripts/merger.sh ~/.
cp $builddir/grafioschtrader/util/shellscripts/gt_to_g_rename.sh ~/.
chmod +x ~/gt_to_g_rename.sh
cp $builddir/grafioschtrader/util/shellscripts/gtup{front,back}*.sh ~/.
~/checkversion.sh
if [ $? -ne 0 ]; then
  exit 1
fi

# Merge configuration files if they exist
cd $builddir

# Rename library-owned deployment properties (gt. -> g., GitHub issue #75) in the
# saved user configuration before it is merged. merger.sh matches keys exactly, so
# without this the user value of a renamed key would be replaced by the template
# default. Stays a no-op as long as the new template still uses the gt.* names.
~/gt_to_g_rename.sh -s "$GT_PROF_PATH/$GT_PROF" -i "$GT_PROF" -i "$GT_PROF_PROD"
if [ $? -ne 0 ]; then
    echo "ERROR: Migration der Konfigurationsschluessel fehlgeschlagen!"
    echo "Die gesicherte Konfiguration wurde nicht veraendert: $builddir/$GT_PROF"
    echo "Konflikt beheben und gtupdate.sh erneut starten."
    exit 1
fi

# Spring Boot 4.2 deprecated server.forward-headers-strategy in favour of
# server.request.header.forwarded.strategy, removes the old name in 4.4 and refuses to start
# when both are set. Hosts set up by the Linux installer carry the old name in the saved
# configuration, so it is renamed there; where both are present the old line is dropped.
for f in "$GT_PROF" "$GT_PROF_PROD"; do
    [ -f "$f" ] || continue
    grep -q '^[[:space:]]*server\.forward-headers-strategy[[:space:]]*=' "$f" || continue
    if grep -q '^[[:space:]]*server\.request\.header\.forwarded\.strategy[[:space:]]*=' "$f"; then
        sed -i '/^[[:space:]]*server\.forward-headers-strategy[[:space:]]*=/d' "$f"
    else
        sed -i 's/^\([[:space:]]*\)server\.forward-headers-strategy\([[:space:]]*=\)/\1server.request.header.forwarded.strategy\2/' "$f"
    fi
    if [ $? -ne 0 ]; then
        echo "ERROR: server.forward-headers-strategy konnte in $builddir/$f nicht umbenannt werden."
        exit 1
    fi
done

if [ -f $GT_PROF ]; then
   mv $GT_PROF_PATH/$GT_PROF ${GT_PROF}.new
   ~/merger.sh -i $GT_PROF -s ${GT_PROF}.new -o $GT_PROF_PATH/$GT_PROF
   if [ $? -ne 0 ]; then
       echo "ERROR: merger.sh fehlgeschlagen! Stelle Backup wieder her..."
       cp "$builddir/$GT_PROF" "$GT_PROF_PATH/$GT_PROF"
       exit 1
   fi
fi
if [ -f $GT_PROF_PROD ]; then
   cp $GT_PROF_PROD $GT_PROF_PATH/.
fi

# Cleanup: Marker und temporaere Dateien entfernen
rm -f "$BACKUP_DONE_MARKER"
rm -f "$builddir/${GT_PROF}.new"

# Execute final steps
cd ~
~/gtupfrontback.sh
update_status=$?

# Only a warning: stopping the update would withhold GT's own fixes from such a host as well. The check mirrors the
# Linux installer (util/installer/src/20-compat.sh), which also treats Raspbian and Armbian like their base.
(
  [ -r /etc/os-release ] || exit 0
  . /etc/os-release
  distro=${ID:-}
  if [ "$distro" != debian ] && [ "$distro" != ubuntu ]; then
    case " ${ID_LIKE:-} " in
      *' ubuntu '*) distro=ubuntu ;;
      *' debian '*) distro=debian ;;
      *) exit 0 ;;
    esac
  fi
  case "$distro:${VERSION_ID:-}" in
    debian:12|debian:13|ubuntu:22.04|ubuntu:24.04|ubuntu:26.04) ;;
    *)
      echo "WARNING: ${PRETTY_NAME:-This system} is not a supported release (Debian 12 or 13, Ubuntu 22.04, 24.04 or 26.04)."
      echo "WARNING: Releases out of support receive no security updates: upgrade this host." ;;
  esac
)

# Installations older than the server.address line of the installer and the wiki keep Tomcat's HTTP port open on every
# address of the host, past the web server and without TLS. This is not changed here, because the web server may run on
# another host. Any explicit value, also 0.0.0.0, counts as a decision and ends the warning.
if ! grep -Eqs '^[[:space:]]*server\.address[[:space:]]*[=:][[:space:]]*[^[:space:]]' \
    "$builddir/$GT_PROF_PATH/$GT_PROF" "$builddir/$GT_PROF_PATH/$GT_PROF_PROD" &&
  ! grep -Eqs '^[^#]*(server\.address|SERVER_ADDRESS)=[^[:space:]]' ~/grafioschtrader.sh; then
  echo "WARNING: server.address is not set: the HTTP port of GT may be reachable from the network, past the web server."
  echo "WARNING: If the web server runs on this host, add the following after the JAR name in ~/grafioschtrader.sh"
  echo "WARNING:   --server.address=127.0.0.1"
  echo "WARNING: and restart the service: sudo systemctl stop grafioschtrader.service, then start instead of stop."
  echo "WARNING: Or add the line server.address=127.0.0.1 to $builddir/$GT_PROF_PATH/$GT_PROF_PROD"
  echo "WARNING: and run ./gtupbackend.sh. To keep the port open on purpose, use 0.0.0.0 instead of 127.0.0.1."
  echo "WARNING: See https://github.com/grafioschtrader/grafioschtrader/wiki/Updating-GT"
fi
exit $update_status
