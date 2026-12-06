#!/bin/bash
# Updates Grafioschtrader to the newest release. Opened by a double click in Finder; keeps the window open until Enter.
cd "$(dirname "$0")" || exit 1
bash ./update.sh latest "$@"
rc=$?
read -r -p "Press Enter to close this window. " _
exit "$rc"
