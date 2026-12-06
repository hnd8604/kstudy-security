#!/usr/bin/env bash
# Tạo CA riêng và chứng chỉ server cho demo trong mạng LAN (không cần tên miền).
# Dùng:  ./scripts/gen-certs.sh 192.168.1.10      (IP LAN của máy chạy server; hoặc một tên máy, ví dụ kstudy.local)
#
# Kết quả:
#   backend/certs/server.crt  chứng chỉ server (công khai)
#   backend/certs/server.key  KHÓA RIÊNG của server (0600; chỉ chủ tệp và UID 10001 của container api đọc được)
#   backend/certs/ca.crt      chứng chỉ CA (công khai) để chép vào app Android
#   ${KSTUDY_CA_DIR:-$HOME/.kstudy-ca}/ca.key   KHÓA RIÊNG CỦA CA, cố ý nằm NGOÀI dự án (xem cảnh báo bên dưới)
#
# Spring Boot tự chạy HTTPS (không còn Nginx), docker-compose.yml chỉ mount server.crt và server.key (chỉ đọc) vào container.
# Sau đó:
#  - Chép backend/certs/ca.crt vào app Android: res/raw/kstudy_ca.crt, khai báo trong network_security_config.xml
#  - Ghim (pin) khóa công khai bằng chuỗi SPKI SHA-256 mà script in ra ở cuối
#
# Chạy lại script khi cần chứng chỉ server mới: CA cũ trong KSTUDY_CA_DIR được GIỮ NGUYÊN (app Android đã ghim CA vẫn dùng được),
# chỉ cấp lại server.crt/server.key. Muốn CA mới thì tự xóa thư mục KSTUDY_CA_DIR trước.
set -euo pipefail
cd "$(dirname "$0")/.."

LAN_HOST="${1:?Cần truyền IP LAN (hoặc tên máy) của máy chạy server, ví dụ: ./scripts/gen-certs.sh 192.168.1.10}"
OUT=certs
CA_DIR="${KSTUDY_CA_DIR:-$HOME/.kstudy-ca}"
# UID của user chạy trong container api: PHẢI trùng với "adduser -u 10001" trong Dockerfile
KSTUDY_API_UID=10001

# T7: UID 10001 là số CỐ ĐỊNH. Nếu máy chủ đã có một user thật mang UID này (getent passwd 10001) thì user đó (không phải container) đọc được server.key qua ACL
# và đọc được /proc/<pid>/environ của tiến trình trong container (chứa bí mật trong .env): hai user cùng UID là cùng một người với kernel.
# Chỉ cảnh báo (không dừng): ai chạy script quyết định có đổi UID hay không. Cách tránh: đổi UID user đó, hoặc đổi cả "adduser -u" trong Dockerfile
# lẫn KSTUDY_API_UID ở đây sang số chưa dùng, hoặc bật userns-remap cho Docker.
if command -v getent >/dev/null 2>&1; then
    if existing="$(getent passwd "$KSTUDY_API_UID")" && [[ -n "$existing" ]]; then
        echo "CẢNH BÁO: máy chủ đã có user mang UID ${KSTUDY_API_UID} (${existing%%:*}). User này sẽ đọc được server.key (ACL cấp cho UID ${KSTUDY_API_UID})" >&2
        echo "  và đọc được /proc/<pid>/environ của tiến trình api trong container (có bí mật của .env). Xem README mục \"Chứng chỉ và quyền đọc khóa riêng\"." >&2
    fi
fi

umask 077
mkdir -p "$OUT" "$CA_DIR"
chmod 700 "$OUT" "$CA_DIR"

# Dùng IP: lấy làm SAN kiểu IP; còn lại coi là tên máy (SAN kiểu DNS)
SAN="DNS:localhost,IP:127.0.0.1"
if [[ "$LAN_HOST" =~ ^[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+$ || "$LAN_HOST" == *:* ]]; then
    [[ "$LAN_HOST" == "127.0.0.1" ]] || SAN="${SAN},IP:${LAN_HOST}"
elif [[ "$LAN_HOST" != "localhost" ]]; then
    SAN="${SAN},DNS:${LAN_HOST}"
fi

# 1. CA riêng. ca.key nằm NGOÀI dự án: ai đọc được ca.key thì ký được chứng chỉ cho BẤT KỲ máy nào mà app Android đã tin (đã ghim CA) và
#    đóng vai server giả. Vì vậy nó không nằm trong thư mục được mount vào container hay được build vào image, và không commit.
if [[ -f "$CA_DIR/ca.key" && -f "$CA_DIR/ca.crt" ]]; then
    echo "Dùng lại CA có sẵn trong $CA_DIR"
else
    openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$CA_DIR/ca.key"
    openssl req -x509 -new -key "$CA_DIR/ca.key" -sha256 -days 825 -subj "/CN=Kstudy Demo CA" \
        -addext "basicConstraints=critical,CA:TRUE" -addext "keyUsage=critical,keyCertSign,cRLSign" \
        -out "$CA_DIR/ca.crt"
    chmod 600 "$CA_DIR/ca.key"
fi
cp "$CA_DIR/ca.crt" "$OUT/ca.crt"

# 2. Khóa + chứng chỉ server (khóa dạng PKCS#8 PEM, Spring Boot đọc trực tiếp), có SAN cho localhost và IP/tên máy LAN
openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -out "$OUT/server.key"
openssl req -new -key "$OUT/server.key" -subj "/CN=kstudy-api" -out "$OUT/server.csr"
cat > "$OUT/server.ext" <<EOF
basicConstraints=CA:FALSE
keyUsage=digitalSignature
extendedKeyUsage=serverAuth
subjectAltName=${SAN}
EOF
openssl x509 -req -in "$OUT/server.csr" -CA "$CA_DIR/ca.crt" -CAkey "$CA_DIR/ca.key" -CAcreateserial -CAserial "$CA_DIR/ca.srl" \
    -days 397 -sha256 -extfile "$OUT/server.ext" -out "$OUT/server.crt"
rm -f "$OUT/server.csr" "$OUT/server.ext"
chmod 644 "$OUT/server.crt" "$OUT/ca.crt"
chmod 600 "$OUT/server.key"

# 3. Quyền đọc khóa riêng cho user trong container (UID 10001) mà KHÔNG mở cho user khác trên máy chủ.
#    Tệp được bind mount vào container, và trong container quyền được kiểm theo số UID của tệp: chủ tệp là user của bạn (vd 1000) còn
#    tiến trình trong container là 10001, nên chmod 600 một mình sẽ khiến API không đọc được khóa. Cách giải: ACL cho đúng UID 10001 đọc,
#    tệp vẫn 0600 với mọi user khác (không dùng chmod 644/640 làm mở khóa cho cả máy).
if command -v setfacl >/dev/null 2>&1 && setfacl -m "u:${KSTUDY_API_UID}:r" "$OUT/server.key" 2>/dev/null; then
    echo "Đã cấp quyền đọc server.key cho UID ${KSTUDY_API_UID} (container api) bằng ACL; user khác không đọc được."
else
    echo "CẢNH BÁO: không đặt được ACL (thiếu lệnh setfacl, hoặc hệ thống file không hỗ trợ ACL)." >&2
    echo "  server.key đang 0600 nên container api (UID ${KSTUDY_API_UID}) sẽ KHÔNG đọc được và không khởi động." >&2
    echo "  Cách khắc phục an toàn: sudo chown ${KSTUDY_API_UID}:${KSTUDY_API_UID} $(pwd)/$OUT/server.key   (giữ nguyên 0600)" >&2
    echo "  KHÔNG chmod 644/640 để 'cho chạy được': khóa sẽ lộ cho mọi user trên máy chủ." >&2
    exit 1
fi

spki() { openssl x509 -in "$1" -pubkey -noout | openssl pkey -pubin -outform der | openssl dgst -sha256 -binary | base64; }

echo
echo "Đã tạo chứng chỉ trong backend/$OUT/ cho: ${LAN_HOST} (SAN: ${SAN})"
echo "Pin cho SSL Pinning (SPKI SHA-256):"
echo "  server: $(spki "$OUT/server.crt")"
echo "  CA    : $(spki "$OUT/ca.crt")   (nên ghim cả CA làm pin dự phòng khi thay chứng chỉ server)"
echo
echo "!! ca.key nằm ở: $CA_DIR/ca.key"
echo "!! Đây là khóa có thể ký chứng chỉ giả cho mọi server mà app Android đã tin. GIỮ KÍN: không commit, không chép vào dự án,"
echo "!! không mount vào container, không gửi qua chat/email. Chỉ cần dùng nó khi chạy lại script này để cấp lại chứng chỉ server."
