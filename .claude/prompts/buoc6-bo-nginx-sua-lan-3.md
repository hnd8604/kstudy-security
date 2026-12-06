# Yêu cầu giao cho agent backend-dev – Bước 6: bỏ Nginx, Spring Boot tự chạy HTTPS, sửa lỗi lần 3

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng "Phát hiện bảo mật chưa xử lý" có vị trí chi tiết của từng mã S1–S10, R3…). Hiện trạng: `cd backend && ./gradlew cleanTest test` → 192 test, 190 đạt, 0 trượt, 2 skipped (L2 + PHÁT HIỆN @Email Cf). Toàn bộ `backend/` chưa commit. Đường dẫn code tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.

**Quyết định của người dùng (05/12/2026):** đề bài KHÔNG yêu cầu Nginx → **bỏ Nginx hoàn toàn**. HTTPS vẫn bắt buộc (app Android dùng SSL pinning, cấm `http://`), nên Spring Boot (Tomcat nhúng) tự làm TLS. Các việc lớn (mã hóa dạng stream, R10, L2, L6, R12) vẫn ĐỂ SAU.

Lưu ý: có 9 file test do test-engineer viết dở (bước 5a, chưa có trong commit nào, đang xanh): `auth/LoginLockLifecycleTest.kt`, `common/RateLimitPathCoverageTest.kt`, `common/RateLimitKeyCapTest.kt`, `common/TextPatternsTest.kt`, `leave/LeaveDownloadConcurrencyTest.kt`, `leave/LeaveTextCharsetTest.kt`, `leave/LeaveSubmitInProgressTest.kt`, `leave/LeaveListAuditEdgeTest.kt`, `leave/LeaveSubmitLockDeterministicTest.kt` (dưới `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`). Không xóa. Nếu hành vi đổi theo yêu cầu dưới đây (ví dụ S6 fail-open thay cho 429 khi tràn khóa, S8 nới chặn Cf) thì sửa test cho khớp hành vi MỚI và ghi rõ trong báo cáo.

## A. Bỏ Nginx (việc chính)

1. Xóa `backend/nginx/` (nginx.conf, templates/, certs/.gitkeep) và service `nginx` trong `docker-compose.yml`. Bỏ phần subnet cố định / IP tĩnh / `ip_range` / `KSTUDY_NGINX_IP` nếu không còn cần.
2. **TLS trong Spring Boot**: dùng SSL bundle PEM (`spring.ssl.bundle.pem.<tên>` + `server.ssl.bundle`), chỉ TLS 1.2 và 1.3, cipher ECDHE + AEAD (không CBC, không RSA key exchange). Cổng HTTPS cấu hình được (mặc định 8443, không cần cap NET_BIND_SERVICE). **Không có cổng HTTP thường mở ra ngoài**; bỏ chuyển hướng HTTP→HTTPS (ghi vào tài liệu). HSTS qua header của Spring Security: kiểm tra thật là có header trên HTTPS.
   - Test (MockMvc) và `bootRun` khi phát triển: chọn cách đơn giản, an toàn (ví dụ TLS bật khi có biến đường dẫn chứng chỉ, test chạy không TLS). Nhưng trong `docker compose` TLS phải luôn bật: thiếu chứng chỉ thì container KHÔNG khởi động (fail-fast, có thông báo tiếng Việt rõ ràng), không lặng lẽ chạy HTTP.
3. **Chứng chỉ**: `scripts/gen-certs.sh` ghi `server.crt`/`server.key`/`ca.crt` vào thư mục mới (ví dụ `backend/certs/`, có trong `.gitignore` và `.dockerignore`, thư mục 0700). **`ca.key` ra ngoài dự án** (ví dụ `${KSTUDY_CA_DIR:-$HOME/.kstudy-ca}`), có cảnh báo. Compose chỉ mount `server.crt` và `server.key` (read-only) vào api; api vẫn `cap_drop: [ALL]`, `no-new-privileges`, `read_only`, chạy user thường, KHÔNG thêm cap nào (S5). Giải quyết quyền đọc khóa cho user trong container (ví dụ ghim UID trong Dockerfile, hoặc compose `secrets:`), sao cho user khác trên máy chủ không đọc được khóa. Giải thích lựa chọn trong comment.
4. **Health/healthcheck**: busybox wget có thể không hỗ trợ HTTPS. Gợi ý: `management.server.port` riêng, `management.server.address=127.0.0.1` (HTTP, chỉ trong container, KHÔNG publish), healthcheck gọi cổng đó. Kiểm tra endpoint actuator nào lộ ra cổng chính, chỉ giữ tối thiểu. Kiểm tra RateLimitFilter có áp lên cổng quản trị không (liên quan S6).
5. **IP client**: không còn proxy → không tin bất kỳ header `X-Forwarded-*`/`Forwarded` nào (`server.forward-headers-strategy: none`), bỏ `APP_TRUSTED_PROXIES` và `server.tomcat.remoteip.*` nếu không còn dùng. Code/test của proxy tin cậy (`common/IpAddresses.kt`, `TrustedProxyTest`, `AuditIpTest`, `RateLimitSpoofingTest`, `IntegrationTest`, `AuditService`, `LoginRateLimiter`, `RateLimitFilter`…): gỡ phần không còn ý nghĩa, NHƯNG phải còn test chứng minh client gửi `X-Forwarded-For`/`Forwarded`/`X-Real-IP` giả không đổi được IP dùng cho rate limit và audit.
6. **Thay các lớp bảo vệ Nginx từng làm** (bằng Tomcat/Spring, không thêm thành phần mới):
   - Slowloris / slow-read: `server.tomcat.connection-timeout` ngắn (ví dụ 10–20s), `keep-alive-timeout`, `max-connections`, `threads.max`, `accept-count`, `max-http-request-header-size`, `max-swallow-size`. Kiểm tra (đọc mã Tomcat hoặc thử thật) timeout có áp cho cả lúc GHI response chậm không; nếu không thì nói rõ.
   - Giới hạn body: multipart `max-file-size`/`max-request-size` vẫn do Tomcat áp trước code. Tệp tạm multipart vẫn chỉ trong tmpfs `/tmp`.
   - Thay `limit_conn` cho upload/tải tệp: semaphore tải tệp đã có; thêm semaphore toàn cục cho upload (phần còn lại của R3), hết chỗ trả 429 ngay, không xếp hàng.
7. Cập nhật: `docker-compose.yml`, `Dockerfile` (EXPOSE, UID), `.env.example`, `.gitignore`, `.dockerignore`, `backend/README.md` (cách chạy, curl `--cacert`, bảng cơ chế bảo mật: dòng nào trước trỏ tới Nginx thì trỏ lại cơ chế mới), `docs/api-contract.md` (base URL/cổng, bỏ redirect, mọi hành vi API mới; CLAUDE.md yêu cầu cập nhật file này TRƯỚC khi đổi API), `docs/huong-dan-agent-skill.md` (mục SSL pinning: "chứng chỉ server" thay vì "chứng chỉ Nginx"; lộ trình mục 8 bỏ Nginx).

## B. Lỗi còn lại phải sửa

- **S2 (Medium)**: giữ permit semaphore tải tệp tới khi GHI xong response (ví dụ `StreamingResponseBody` hoặc ghi trực tiếp vào output stream rồi nhả trong `finally`), kèm timeout ghi (mục A.6). Test: permit chưa nhả khi response chưa ghi xong; nhả cả khi client ngắt / lỗi.
- **S4 (Medium)**: đăng nhập đúng không được ghi đè cả dòng `users` từ entity cũ (đảo ngược resetPassword/disable của admin chạy đồng thời). Dùng UPDATE nguyên tử có điều kiện cho các cột đăng nhập (failed_attempts, locked_until, last_login…) hoặc `@Version`; nếu `@Version` thì cần V5 (không sửa V1–V4). Test tái hiện chạy đồng thời (đỏ trước khi sửa).
- **S6 (Medium)**: trần 50.000 khóa đầy thì **fail-open** cho khóa mới (không 429 toàn bộ) + log cảnh báo có giới hạn tần suất (không log IP/username thô hàng loạt). Bộ đếm theo username: kẻ tấn công chọn được khóa → xem lại cách giới hạn (ví dụ trần riêng, khóa HMAC, dọn khóa hết hạn trước khi coi là đầy). Test đỏ trước khi sửa.
- **R3 phần còn lại (Medium)**: ngân sách RAM container: heap (MaxRAMPercentage) + tmpfs `/tmp` + non-heap phải < `mem_limit` có dư. Ghi phép tính trong comment compose/Dockerfile. Semaphore upload (A.6).
- **S9 (Low)**: username không tồn tại không ghi nguyên văn vào audit (có thể là mật khẩu gõ nhầm ô) → ghi HMAC (dùng khóa HMAC sẵn có trong `crypto/`) hoặc chuỗi đã che. Test.
- **@Email nhận ký tự Cf (Low)**: thêm `@Pattern(SINGLE_LINE)` (hoặc tương đương) cho các trường email (`UpdateProfileRequest`, `CreateUserRequest`, và DTO khác có email). Bỏ `@Disabled` ở `common/TextPatternsTest.kt:132` → test phải xanh.
- **S8 (Low)**: MULTI_LINE chỉ chặn Cc (trừ `\n\r\t`) + ký tự bidi (U+202A–202E, U+2066–2069) + U+2028/2029; không chặn mọi Cf (để emoji ZWJ, U+00AD dán từ Word/Zalo qua được). SINGLE_LINE thêm chặn surrogate lẻ (Cs), U+2028/2029. Cập nhật `TextPatternsTest`/`LeaveTextCharsetTest` cho khớp.

## C. Low/Info, làm nếu rẻ
- **S7**: rate limit đăng nhập kiểm TRƯỚC khi mở transaction; bcrypt ngoài transaction nếu không phức tạp.
- **S10**: xoay vòng refresh token nguyên tử (`UPDATE … WHERE revoked = false RETURNING` hoặc PESSIMISTIC_WRITE); 2 request song song cùng token → chỉ 1 thành công. Test.
- **R13**: ghim digest image nếu lấy được digest THẬT (`docker buildx imagetools inspect` / `docker pull`), không bịa.
- `handleOther` (GlobalExceptionHandler) không log message có thể chứa "Failing row contains…" dữ liệu người dùng.

## Không làm lần này (ghi trong báo cáo)
Mã hóa dạng stream, R10 (container migrate, owner không superuser, HMAC hash chain), L2 (AAD), L6, R12.

## Ràng buộc
- Không đụng `app/`. Không commit. Không sửa V1–V4; cần schema mới thì V5.
- Comment và thông báo lỗi tiếng Việt. Không log mật khẩu, token, tọa độ thô.
- S2, S4, S6, S9, S10: xác nhận test mới ĐỎ trước khi sửa, XANH sau khi sửa (ghi rõ trong báo cáo).
- Cuối cùng: `cd backend && ./gradlew cleanTest test`, báo kết quả THẬT (tổng / đạt / trượt / skipped). Không để test đỏ; không `@Disabled` thêm để che lỗi. Chạy thêm `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew test --tests '*AttendanceSecurityTest*'`.
- Chạy thử thật: sao `backend/` (không kèm build/.gradle) sang `/tmp/claude-1000/s/468410005617/scratchpad/compose-test/`, ở đó tạo `.env` bằng `gen-secrets.sh` và chứng chỉ bằng `gen-certs.sh 127.0.0.1` (đặt `KSTUDY_CA_DIR` vào scratchpad, đừng ghi vào `$HOME`), `docker compose up -d --build`, đợi healthy, rồi kiểm:
  `curl --cacert <ca.crt> -sI https://localhost:8443/...` (có HSTS), `curl --tlsv1.1 --tls-max 1.1 ...` phải thất bại, `curl http://localhost:8443/...` không trả dữ liệu API, cổng quản trị KHÔNG truy cập được từ máy chủ, `openssl s_client` xem giao thức/cipher; xong `docker compose down -v`. KHÔNG tạo `.env` hay chứng chỉ thật trong repo.

## Báo cáo
Với MỖI mục (A.1–A.7, S2, S4, S6, R3, S9, @Email, S8, và mục C đã làm): sửa thế nào (file:dòng), test nào chứng minh, đã xác nhận đỏ trước chưa. Xác nhận S1, S3, S5, R9 và phần Nginx của S2/R13 đã biến mất cùng Nginx (hoặc nói cái gì còn). Lớp bảo vệ nào của Nginx bị mất mà không thay được. File tạo/sửa/xóa. Kết quả test và kết quả chạy compose thật.
