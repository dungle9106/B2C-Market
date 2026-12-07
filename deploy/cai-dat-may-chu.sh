#!/usr/bin/env bash
# Run once on a fresh Ubuntu server (Oracle Cloud Always Free, Ampere A1 / ARM, Ubuntu 22.04 or 24.04):
#   bash cai-dat-may-chu.sh
# Installs Docker, opens ports 80/443 in the server's own firewall (Oracle's Ubuntu images block them),
# and clones the project into ~/B2C-Market.
set -euo pipefail

REPO="${REPO:-https://github.com/dungle9106/B2C-Market.git}"
BRANCH="${BRANCH:-phat-trien-tinh-nang}"

echo "== 1. Docker"
if ! command -v docker >/dev/null; then
  curl -fsSL https://get.docker.com | sudo sh
  sudo usermod -aG docker "$USER"
fi

echo "== 2. Tường lửa trong máy: mở cổng 80 và 443"
# Oracle's images end the INPUT chain with a REJECT rule: insert ACCEPT rules before it and keep them after reboot
for port in 80 443; do
  sudo iptables -C INPUT -p tcp --dport "$port" -j ACCEPT 2>/dev/null || sudo iptables -I INPUT 5 -p tcp --dport "$port" -j ACCEPT
done
sudo DEBIAN_FRONTEND=noninteractive apt-get install -y iptables-persistent git >/dev/null
sudo netfilter-persistent save

echo "== 3. Mã nguồn"
if [ ! -d ~/B2C-Market ]; then
  git clone --branch "$BRANCH" "$REPO" ~/B2C-Market
fi
cp -n ~/B2C-Market/deploy/.env.example ~/B2C-Market/deploy/.env || true

cat <<EOF

Xong. Việc tiếp theo:
  1. Đăng xuất rồi SSH vào lại (để dùng được lệnh docker không cần sudo)
  2. nano ~/B2C-Market/deploy/.env    -> điền DOMAIN, DB_PASSWORD, JWT_SECRET
     (tạo chuỗi ngẫu nhiên: openssl rand -hex 24  và  openssl rand -hex 48)
  3. Chép dữ liệu lên (xem docs/HUONG-DAN-DEPLOY.md) rồi chạy: bash ~/B2C-Market/deploy/nap-du-lieu.sh
     hoặc chạy với database trống: cd ~/B2C-Market/deploy && docker compose -f docker-compose.prod.yml up -d --build
EOF
