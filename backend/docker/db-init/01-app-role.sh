#!/bin/sh
# Chạy MỘT LẦN khi Postgres tạo database lần đầu (image postgres chạy mọi file trong /docker-entrypoint-initdb.d).
# Tạo role ứng dụng: LOGIN, không superuser, không tạo DB/role. Quyền trên bảng do migration V3 cấp (Flyway chạy bằng role chủ sở hữu).
# Tên và mật khẩu lấy từ biến môi trường, không viết cứng ở đây.
set -eu

: "${DB_APP_USER:?Chưa đặt DB_APP_USER}"
: "${DB_APP_PASSWORD:?Chưa đặt DB_APP_PASSWORD}"

# :"app_user" và :'app_password' là cách psql tự quote định danh và chuỗi, không nối chuỗi SQL bằng tay
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
    --set=app_user="$DB_APP_USER" --set=app_password="$DB_APP_PASSWORD" --set=db_name="$POSTGRES_DB" <<'SQL'
CREATE ROLE :"app_user" LOGIN PASSWORD :'app_password' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
GRANT CONNECT ON DATABASE :"db_name" TO :"app_user";
SQL
