# Image gốc ghim theo digest (R13): build lặp lại được và không bị đổi ngầm khi tag được đẩy bản mới. Digest lấy từ registry (Docker-Content-Digest của
# index đa kiến trúc) ngày 05/12/2026. Cập nhật có chủ đích: lấy digest mới của tag, chạy lại build và test, rồi sửa dòng FROM.
# --- Bước 1: build file jar ---
FROM eclipse-temurin:21-jdk@sha256:c861c938f5ca89b5f2c22ac53d1dc270a1b029bace4fbccb6aa7966d569656d0 AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test

# --- Bước 2: image chạy, chỉ có JRE, không có mã nguồn và công cụ build ---
FROM eclipse-temurin:21-jre-alpine@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70
WORKDIR /app
# Chạy bằng user thường, không dùng root. UID/GID GHIM CỨNG = 10001 (không để hệ thống tự cấp số): docker-compose.yml mount khóa riêng TLS
# (backend/certs/server.key) từ máy chủ vào container, và scripts/gen-certs.sh cấp quyền ĐỌC cho đúng UID 10001 bằng ACL (tệp vẫn 0600 với mọi
# user khác trên máy chủ). Đổi số này thì phải đổi cả KSTUDY_API_UID trong scripts/gen-certs.sh.
RUN addgroup -S -g 10001 kstudy && adduser -S -u 10001 -G kstudy kstudy
COPY --from=build /src/build/libs/*-SNAPSHOT.jar app.jar
# Thư mục file minh chứng: ngoài /app, chỉ user kstudy đọc/ghi được (gắn volume ở docker-compose.yml)
RUN mkdir -p /var/kstudy/uploads && chown kstudy:kstudy /var/kstudy/uploads && chmod 700 /var/kstudy/uploads
ENV APP_STORAGE_DIR=/var/kstudy/uploads
# Image này CHỈ chạy HTTPS: profile "tls" (application-tls.yml) + APP_TLS_REQUIRED=true nghĩa là thiếu chứng chỉ/khóa thì tiến trình thoát ngay
# với thông báo rõ ràng (TlsFailFastListener), không bao giờ chạy HTTP thường. docker-compose.yml đặt lại đúng các giá trị này.
ENV SPRING_PROFILES_ACTIVE=tls \
    APP_TLS_REQUIRED=true
USER kstudy
# Cổng HTTPS (KSTUDY_HTTPS_PORT, mặc định 8443). Cổng quản trị 8081 chỉ nghe trên loopback trong container, không EXPOSE và không publish.
EXPOSE 8443
# NGÂN SÁCH RAM (R3). docker-compose.yml đặt mem_limit: 1g cho container. Tổng mọi thứ nằm trong cgroup phải NHỎ HƠN mem_limit, nếu không kernel
# OOM-kill cả container (không có OutOfMemoryError, không có log). Phép tính trường hợp xấu nhất (MB):
#   heap          = MaxRAMPercentage 45% của 1024                              = 460
#   metaspace     = MaxMetaspaceSize                                           = 128
#   code cache    = ReservedCodeCacheSize                                      =  64
#   direct buffer = MaxDirectMemorySize (NIO của Tomcat)                       =  64
#   stack luồng   = ~75 luồng (Tomcat tối đa 50 + GC/JIT/Hikari/...) x 1 MB   =  75
#   GC + JVM nội bộ ~ 10% heap                                                 =  46
#   bộ đệm TLS    = 300 kết nối x ~70 KB (bộ đệm SSLEngine + Tomcat, T10)      =  21
#   ------------------------------------------------------------ tiến trình JVM = 858
#   tmpfs /tmp (tệp tạm multipart nằm trong RAM; 2 lượt upload x 17 MB = 34)   =  48
#   ------------------------------------------------------------ TỔNG          = 906  <  1024  (dư ~118 MB, ~11%)
# Bộ đệm TLS (T10): mỗi kết nối HTTPS giữ bộ đệm mạng + bộ đệm SSLEngine ~50-70 KB; nằm trong direct buffer (64 MB, đã tính) và heap. max-connections
# của Tomcat hạ từ 1000 xuống 300 (application.yml) để 300 x 70 KB ~ 21 MB là trần thật, thay vì 1000 kết nối ~ 70 MB làm tràn dòng "direct buffer" ở trên.
# Heap 460 MB đủ cho: ~120 MB nền (Spring, Hibernate) + 2 upload đồng thời (mỗi lượt ~55 MB: 3 tệp x 5 MB + bản sao Base64/mã hóa) + 4 lượt tải
# đồng thời (mỗi lượt 1 mảng <= 5 MB giữ tới khi ghi xong) ~ 290 MB. Đổi mem_limit hoặc các hạn mức đồng thời thì tính lại bảng này.
# ExitOnOutOfMemoryError: hết heap thì thoát tiến trình NGAY (để Docker khởi động lại, xem restart trong docker-compose.yml) thay vì
# chạy tiếp ở trạng thái nửa sống nửa chết (luồng chết vì OOM, API treo mà healthcheck có thể vẫn báo ổn).
# -Djdk.tls.rejectClientInitiatedRenegotiation=true (T11): từ chối việc CLIENT yêu cầu thương lượng lại TLS 1.2 (tấn công renegotiation làm tốn CPU của server:
# mỗi lần là một bắt tay đầy đủ). TLS 1.3 không có renegotiation nên không ảnh hưởng app.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=45", "-XX:MaxMetaspaceSize=128m", "-XX:ReservedCodeCacheSize=64m", "-XX:MaxDirectMemorySize=64m", "-XX:+ExitOnOutOfMemoryError", "-Djdk.tls.rejectClientInitiatedRenegotiation=true", "-jar", "/app/app.jar"]
