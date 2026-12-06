#!/bin/bash
# Removes Grafioschtrader from Docker Desktop. Opened by a double click in Finder; keeps the window open until Enter.
cd "$(dirname "$0")" || exit 1
bash ./uninstall.sh "$@"
rc=$?
read -r -p "Press Enter to close this window. " _
exit "$rc"
