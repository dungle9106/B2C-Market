#!/usr/bin/env bash
# On the server, once, before the site is first started: loads the database and the images exported by
# xuat-du-lieu.ps1 (deploy/du-lieu/marketplace.sql, deploy/du-lieu/uploads.tar.gz), then starts everything.
#   bash ~/B2C-Market/deploy/nap-du-lieu.sh
set -euo pipefail
cd "$(dirname "$0")"
DC="docker compose -f docker-compose.prod.yml"

[ -f .env ] || { echo "Thiếu deploy/.env (cp .env.example .env rồi điền)"; exit 1; }
[ -f du-lieu/marketplace.sql ] || { echo "Thiếu du-lieu/marketplace.sql"; exit 1; }

echo "== 1. Khởi động database"
$DC up -d db
until $DC exec -T db pg_isready -U postgres -d marketplace >/dev/null 2>&1; do sleep 2; done

tables=$($DC exec -T db psql -U postgres -d marketplace -tAc "select count(*) from information_schema.tables where table_schema='public'")
if [ "$tables" != "0" ]; then
  echo "Database đã có $tables bảng: bỏ qua bước nạp để không ghi đè dữ liệu đang chạy."
else
  echo "== 2. Nạp database"
  $DC exec -T db psql -q -v ON_ERROR_STOP=1 -U postgres -d marketplace < du-lieu/marketplace.sql
fi

if [ -f du-lieu/uploads.tar.gz ]; then
  echo "== 3. Chép ảnh vào volume uploads"
  $DC create backend >/dev/null 2>&1 || true   # makes sure the volume exists
  docker run --rm -v shoppi_uploads:/u -v "$PWD/du-lieu":/in:ro alpine sh -c "tar -xzf /in/uploads.tar.gz -C /u && ls /u | wc -l"
fi

echo "== 4. Build và chạy toàn bộ (lần đầu mất vài phút)"
$DC up -d --build
echo "Xong. Xem log: $DC logs -f backend   |   trang web: https://$(grep ^DOMAIN= .env | cut -d= -f2)"
