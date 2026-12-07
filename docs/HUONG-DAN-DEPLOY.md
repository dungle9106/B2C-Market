# Đưa Shoppi lên mạng (miễn phí): Oracle Cloud + DuckDNS + Caddy

Kết quả: trang web chạy ở `https://<ten>.duckdns.org` 24/7, có HTTPS, đủ mọi chức năng (ảnh sản phẩm, AI, chat, VNPay IPN), dữ liệu giống hệt máy phát triển. App mobile trỏ vào cùng địa chỉ đó.

```
Người dùng ──https──> Caddy (80/443, tự cấp chứng chỉ HTTPS)
                        ├── /api, /uploads, /oauth2, /ws ──> backend (Spring Boot) ──> PostgreSQL, Redis, RabbitMQ, review-ai
                        └── còn lại ──────────────────────> frontend (Vue, nginx)
```

Tất cả chạy bằng Docker trên **một máy ảo**; chỉ Caddy mở ra ngoài. Các file nằm trong thư mục [`deploy/`](../deploy).

| File | Dùng để |
|---|---|
| `docker-compose.prod.yml` | Toàn bộ hệ thống trên máy chủ |
| `Caddyfile` | HTTPS và chia đường dẫn cho backend / frontend |
| `.env.example` | Mẫu cấu hình bí mật (chép thành `.env` trên máy chủ) |
| `cai-dat-may-chu.sh` | Cài Docker, mở cổng, tải mã nguồn (chạy 1 lần) |
| `xuat-du-lieu.ps1` | Trên máy Windows: xuất database + ảnh |
| `nap-du-lieu.sh` | Trên máy chủ: nạp database + ảnh, chạy hệ thống |
| `cap-nhat.sh` | Lấy code mới từ GitHub và chạy lại |
| `sao-luu.sh` | Sao lưu database + ảnh (có thể đặt lịch hằng đêm) |

---

## Bước 1. Tạo tài khoản Oracle Cloud (miễn phí)

1. Vào https://www.oracle.com/cloud/free/ → **Start for free**.
2. **Home Region**: chọn **Singapore** (gần Việt Nam nhất). *Không đổi được về sau.*
3. Cần thẻ Visa/Mastercard để xác minh danh tính (Oracle có thể giữ tạm ~1 USD rồi hoàn lại). Tài nguyên "Always Free" không bị tính tiền.

## Bước 2. Tạo máy ảo

**Compute → Instances → Create instance**

| Mục | Chọn |
|---|---|
| Image | **Canonical Ubuntu 24.04** |
| Shape | **Ampere → VM.Standard.A1.Flex**, 4 OCPU, 24 GB RAM (tối thiểu 2 OCPU, 12 GB cũng đủ) |
| Networking | Để mặc định, đảm bảo **Assign a public IPv4 address** được bật |
| SSH keys | **Generate a key pair** → tải **cả 2 file** về (ví dụ `shoppi.key`) |

Bấm **Create**, chờ trạng thái **Running**, ghi lại **Public IP address**.

> Nếu báo **Out of capacity**: thử lại sau vài giờ, đổi *Availability domain*, hoặc giảm còn 2 OCPU / 12 GB. Đây là lỗi thường gặp do máy miễn phí ở Singapore hay hết chỗ.

## Bước 3. Mở cổng 80 và 443 trên Oracle

Trong trang của máy ảo → **Subnet** → **Security Lists** → **Default Security List** → **Add Ingress Rules**, thêm 2 dòng:

| Source CIDR | IP Protocol | Destination Port |
|---|---|---|
| `0.0.0.0/0` | TCP | `80` |
| `0.0.0.0/0` | TCP | `443` |

(Tường lửa bên trong máy Ubuntu sẽ được script ở bước 5 mở.)

## Bước 4. Tên miền miễn phí DuckDNS

1. Vào https://www.duckdns.org, đăng nhập bằng Google/GitHub.
2. Gõ tên muốn dùng (ví dụ `shoppi-nhom04`) → **add domain**.
3. Ô **current ip**: dán Public IP của máy ảo → **update ip**.

Địa chỉ trang web sẽ là `shoppi-nhom04.duckdns.org`.

## Bước 5. Cài đặt máy chủ

Trên máy Windows (PowerShell), trong thư mục chứa file key:

```powershell
ssh -i shoppi.key ubuntu@<PUBLIC_IP>
```

> Nếu Windows báo key "too open": chuột phải file key → Properties → Security → Advanced → Disable inheritance → chỉ để lại tài khoản của bạn.

Trên máy chủ:

```bash
curl -fsSL https://raw.githubusercontent.com/dungle9106/B2C-Market/phat-trien-tinh-nang/deploy/cai-dat-may-chu.sh | bash
exit
```

SSH vào lại, rồi điền cấu hình:

```bash
openssl rand -hex 24     # dùng làm DB_PASSWORD
openssl rand -hex 48     # dùng làm JWT_SECRET
nano ~/B2C-Market/deploy/.env
```

Sửa 3 dòng: `DOMAIN=shoppi-nhom04.duckdns.org`, `DB_PASSWORD=...`, `JWT_SECRET=...` (Ctrl+O, Enter, Ctrl+X để lưu). Các key VNPay, Gmail, OpenAI... có thể để trống và nhập sau trên trang admin.

## Bước 6. Chuyển dữ liệu từ máy phát triển lên

Trên máy Windows, ở thư mục project:

```powershell
powershell -ExecutionPolicy Bypass -File deploy\xuat-du-lieu.ps1
scp -i shoppi.key deploy\du-lieu\marketplace.sql deploy\du-lieu\uploads.tar.gz ubuntu@<PUBLIC_IP>:~/B2C-Market/deploy/du-lieu/
```

(Script hỏi mật khẩu PostgreSQL; tạo `marketplace.sql` ~26 MB và `uploads.tar.gz` ~95 MB.)

Trên máy chủ:

```bash
mkdir -p ~/B2C-Market/deploy/du-lieu   # nếu scp báo thiếu thư mục thì chạy dòng này trước rồi scp lại
bash ~/B2C-Market/deploy/nap-du-lieu.sh
```

Lần đầu mất khoảng 5–10 phút (build backend, frontend, AI). Theo dõi: `cd ~/B2C-Market/deploy && docker compose -f docker-compose.prod.yml logs -f backend` (Ctrl+C để thoát), chờ dòng `Started BackendApplication`.

> Muốn bắt đầu với database trống thay vì dữ liệu demo: bỏ qua bước 6, chạy
> `cd ~/B2C-Market/deploy && docker compose -f docker-compose.prod.yml up -d --build`.

## Bước 7. Mở trang web

Vào `https://shoppi-nhom04.duckdns.org`. Lần đầu Caddy lấy chứng chỉ HTTPS mất vài chục giây.

**Việc cần làm ngay sau khi lên mạng:**

1. **Đổi mật khẩu admin** (`admin@marketplace.local` / `Admin@123`) và cân nhắc đổi mật khẩu các tài khoản demo: trang đã công khai trên Internet.
2. **Nhập lại các API key** trên trang admin (OpenAI/Claude, Gmail, VNPay, GHN, đăng nhập Google/Facebook/GitHub). Lý do: key trong database được mã hóa bằng `JWT_SECRET` của máy phát triển; máy chủ dùng `JWT_SECRET` mới nên không đọc được key cũ (hệ thống coi như chưa cấu hình, không lỗi).
3. Trang admin → mục địa chỉ công khai: kiểm tra là `https://shoppi-nhom04.duckdns.org` (đã đặt sẵn qua biến `OAUTH2_PUBLIC_URL`).

## Bước 8. Cập nhật địa chỉ ở các dịch vụ bên ngoài

| Dịch vụ | Cập nhật |
|---|---|
| **VNPay sandbox** | IPN URL: `https://<DOMAIN>/api/payments/vnpay/ipn` (đăng ký với VNPay). Return URL hệ thống tự gửi theo từng giao dịch. Không cần ngrok nữa. |
| **Google** (Cloud Console → Credentials) | Authorized redirect URI: `https://<DOMAIN>/login/oauth2/code/google` |
| **Facebook** (Developers → Facebook Login) | Valid OAuth Redirect URI: `https://<DOMAIN>/login/oauth2/code/facebook` |
| **GitHub** (Settings → Developer settings → OAuth Apps) | Authorization callback URL: `https://<DOMAIN>/login/oauth2/code/github` |
| **App mobile** | Màn đăng nhập → **⚙ Máy chủ** → nhập `https://<DOMAIN>` |

## Vận hành

```bash
bash ~/B2C-Market/deploy/cap-nhat.sh      # sau khi push code mới lên GitHub
bash ~/B2C-Market/deploy/sao-luu.sh       # sao lưu vào ~/backups (giữ 7 bản gần nhất)
(crontab -l 2>/dev/null; echo "0 3 * * * bash $HOME/B2C-Market/deploy/sao-luu.sh") | crontab -   # sao lưu 3h sáng mỗi ngày

cd ~/B2C-Market/deploy
docker compose -f docker-compose.prod.yml ps               # trạng thái các container
docker compose -f docker-compose.prod.yml logs -f backend  # log backend
docker compose -f docker-compose.prod.yml restart backend  # khởi động lại backend
```

## Lỗi thường gặp

| Hiện tượng | Nguyên nhân / cách xử lý |
|---|---|
| Trình duyệt không vào được, quá thời gian | Chưa mở cổng 80/443 ở **Security List** (bước 3); hoặc chưa chạy `cai-dat-may-chu.sh` (tường lửa trong máy) |
| Lỗi chứng chỉ HTTPS | DuckDNS chưa trỏ đúng IP (bước 4) hoặc `DOMAIN` trong `.env` sai. Xem `docker compose -f docker-compose.prod.yml logs caddy` |
| Trang mở nhưng báo lỗi kết nối API | Backend chưa khởi động xong hoặc lỗi: xem log backend |
| Đăng nhập Google báo `redirect_uri_mismatch` | Chưa thêm redirect URI ở bước 8 |
| Ảnh sản phẩm không hiện | Chưa chép `uploads.tar.gz` (bước 6); chạy lại phần chép ảnh trong `nap-du-lieu.sh` |
| Máy chủ hết dung lượng | `docker system prune -af` (xóa image cũ), xóa bớt `~/backups` |
