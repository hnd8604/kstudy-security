#!/usr/bin/env bash
# Tạo file .env chứa mật khẩu database và các khóa bí mật ngẫu nhiên.
# File .env đã nằm trong .gitignore: KHÔNG commit, KHÔNG gửi cho người khác.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ -f .env ]]; then
    echo ".env đã tồn tại, không ghi đè. Xóa file đó trước nếu muốn tạo khóa mới." >&2
    exit 1
fi

key() { openssl rand -base64 32; }
# Mật khẩu ngẫu nhiên 25 ký tự chữ+số (>= 16 ký tự, ~88 bit ngẫu nhiên); luôn có cả chữ và số để qua PasswordPolicy
strong_password() { echo "Kd9$(openssl rand -hex 11)"; }

umask 077
cat > .env <<EOF
# Role chủ sở hữu: chạy migration Flyway. Ứng dụng KHÔNG dùng role này lúc chạy.
DB_USER=kstudy
DB_PASSWORD=$(openssl rand -hex 24)
# Role ứng dụng: không phải superuser, trên audit_logs chỉ có SELECT + INSERT (V3__app_role_grants.sql)
DB_APP_USER=kstudy_app
DB_APP_PASSWORD=$(openssl rand -hex 24)

# Mỗi khóa một mục đích, mỗi khóa 256 bit
APP_JWT_SECRET=$(key)
APP_AES_KEY=$(key)
APP_HMAC_KEY=$(key)
APP_QR_SECRET=$(key)

APP_ALLOW_SELF_REGISTER=false

# Cổng HTTPS công khai trên máy chủ (Spring Boot tự chạy HTTPS, không có Nginx). Chứng chỉ tạo bằng ./scripts/gen-certs.sh <IP-LAN>.
KSTUDY_HTTPS_PORT=8443

# Dữ liệu mẫu cho demo (admin, gv01, gv02, sv01-sv03). MẶC ĐỊNH TẮT: đổi thành true chỉ khi demo trên máy riêng.
# Mật khẩu dưới đây là của các tài khoản mẫu đó, ngẫu nhiên mỗi lần tạo .env.
APP_SEED_ENABLED=false
APP_SEED_PASSWORD=$(strong_password)
EOF

echo "Đã tạo .env (quyền 600)."
echo "Bước tiếp theo: ./scripts/gen-certs.sh <IP-LAN-của-máy> để tạo chứng chỉ HTTPS (docker compose không khởi động nếu thiếu)."
echo "Dữ liệu mẫu (admin, gv01, sv01...) đang TẮT. Muốn bật khi demo: đặt APP_SEED_ENABLED=true trong .env (database còn trống)."
# Không in mật khẩu ra màn hình (lịch sử terminal, log CI, ảnh chụp màn hình đều giữ lại được): chỉ nói nó nằm ở đâu
echo "Mật khẩu của các tài khoản mẫu đó nằm trong .env (mục APP_SEED_PASSWORD), script này không in ra màn hình."
