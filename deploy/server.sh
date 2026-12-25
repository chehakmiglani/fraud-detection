#!/bin/bash
# Installs or updates the public demo on this server. Safe to run again.
# Usage: server.sh REPO_URL GIT_REF SITE_ADDRESS
set -euo pipefail
repo=$1 ref=$2 site=$3 dir=/opt/fraud-detection
[ -d "$dir/.git" ] || git clone "$repo" "$dir"
cd "$dir"
git fetch --tags origin
git checkout --quiet --detach "origin/$ref" 2>/dev/null || git checkout --quiet --detach "$ref"
umask 077
python3 tools/setup_env.py
sed -i '/^SITE_ADDRESS=/d' .env && echo "SITE_ADDRESS=$site" >> .env
umask 022
docker compose -f compose.yaml -f compose.public.yaml up -d --build --wait --wait-timeout 600
docker image prune -f >/dev/null
echo "Live at https://$site"
