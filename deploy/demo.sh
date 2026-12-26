#!/bin/bash
# Starts the live demo inside GitHub Codespaces, or on any computer with Docker.
set -euo pipefail
cd "$(dirname "$0")/.."
python3 tools/setup_env.py
dc() { docker compose -f compose.yaml -f compose.demo.yaml "$@"; }

start() {
  # Download everything while the Java code builds, instead of one after the other.
  dc pull -q --ignore-buildable & pull=$!
  dc build -q || return 1
  wait "$pull" || return 1
  echo "Downloaded and built. Starting the services."
  # The dashboard starts last, so the page that opens already has something to show.
  dc up -d --wait --wait-timeout 300 --quiet-pull decision-service traffic prometheus || return 1
  dc up -d --wait --wait-timeout 300 grafana
}

echo "Preparing the demo. The first time takes several minutes."
for try in 1 2 3 4 5; do
  start && break
  [ "$try" -lt 5 ] || { echo "Could not start. Run this again: bash deploy/demo.sh"; exit 1; }
  echo "That did not work, trying again in 20 seconds."
  sleep 20
done
if [ -n "${CODESPACE_NAME:-}" ]; then
  url="https://$CODESPACE_NAME-13000.${GITHUB_CODESPACES_PORT_FORWARDING_DOMAIN:-app.github.dev}"
else
  url=http://localhost:13000
fi
echo
echo "Live dashboard: $url"
echo "Finished? Delete this codespace at https://github.com/codespaces so it stops using your free hours."
