#!/usr/bin/env bash
# On the server: backup of the database and the images into ~/backups (keeps the last 7).
#   bash ~/B2C-Market/deploy/sao-luu.sh
# Every night at 3:00:  (crontab -l; echo "0 3 * * * bash $HOME/B2C-Market/deploy/sao-luu.sh") | crontab -
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p ~/backups
stamp=$(date +%Y%m%d-%H%M)
docker compose -f docker-compose.prod.yml exec -T db pg_dump -U postgres -d marketplace --no-owner | gzip > ~/backups/marketplace-$stamp.sql.gz
docker run --rm -v shoppi_uploads:/u:ro alpine tar -czf - -C /u . > ~/backups/uploads-$stamp.tar.gz
ls -1t ~/backups/marketplace-*.sql.gz | tail -n +8 | xargs -r rm
ls -1t ~/backups/uploads-*.tar.gz | tail -n +8 | xargs -r rm
ls -lh ~/backups | tail -4
