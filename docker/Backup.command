#!/bin/bash
# Writes a backup set under backups/. Opened by a double click in Finder; keeps the window open until Enter.
cd "$(dirname "$0")" || exit 1
bash ./backup.sh "$@"
rc=$?
read -r -p "Press Enter to close this window. " _
exit "$rc"
