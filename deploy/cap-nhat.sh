#!/usr/bin/env bash
# On the server: take the newest code from GitHub and rebuild what changed (data is kept in the volumes).
#   bash ~/B2C-Market/deploy/cap-nhat.sh
set -euo pipefail
cd "$(dirname "$0")/.."
git pull --ff-only
cd deploy
docker compose -f docker-compose.prod.yml up -d --build
docker image prune -f >/dev/null
docker compose -f docker-compose.prod.yml ps
