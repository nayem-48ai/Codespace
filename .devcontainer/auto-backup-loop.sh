#!/usr/bin/env bash
set -u

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
INTERVAL=300
if [ -f "$SCRIPT_DIR/.persist-config" ]; then
  # shellcheck disable=SC1091
  source "$SCRIPT_DIR/.persist-config" || true
  INTERVAL="${PERSIST_INTERVAL_SEC:-300}"
fi

while true; do
  sleep "$INTERVAL"
  bash "$SCRIPT_DIR/backup.sh" --quiet --reason=periodic >>/tmp/codespace-persist.log 2>&1 || true
done
