# Yêu cầu giao cho agent backend-dev – Bước 10: sửa lần 5 (sau review bước 9b)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`: bảng "Phát hiện bảo mật chưa xử lý (theo review bước 9b)" có vị trí và hướng sửa của U1–U9. Hiện trạng test: mục "Trạng thái" trong TIEN-DO. Toàn bộ `backend/` chưa commit. Không còn Nginx (Spring Boot tự chạy HTTPS, profile `tls`). Thư mục `backend/nginx/` có thể còn trên đĩa: KHÔNG thử xóa, bỏ qua. Đường dẫn code tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.

**Bối cảnh người dùng (06/12/2026):** sửa thêm trước khi commit; máy chủ chỉ chạy demo trên máy cá nhân (không ra Internet), nhưng đề tài là hệ thống an toàn nên vẫn sửa các lỗi DoS rẻ. U1–U3 do security-auditor SUY RA từ bytecode Tomcat 11.0.27, CHƯA chạy thử: việc đầu tiên là viết test tái hiện, xác nhận ĐỎ đúng lý do. Nếu test chứng minh một mục KHÔNG xảy ra thật, ghi số đo vào báo cáo, giữ test làm hồi quy và không sửa mục đó.

## Phải sửa

**U1 (Medium) – Tomcat đọc bỏ thân sau khi filter đã nhả permit theo IP.** `Http11Processor.endRequest()` đọc bỏ phần thân còn lại SAU khi `chain.doFilter` trả về (cả khi trả 401/429/413/415): Content-Length khai rồi im → giữ luồng tới `connection-timeout` (15s); chunked + chunk-extension/trailer nhỏ giọt (không tính là byte dữ liệu) → giữ luồng gần như vô hạn, và cũng lách hạn tổng 10s/90s của `GuardedServletInputStream` (chỉ kiểm khi `delegate.read` trả dữ liệu). Sửa:
- Valve Tomcat đứng đầu pipeline (qua `TomcatServletWebServerFactory`/`WebServerFactoryCustomizer`): sau `getNext().invoke()`, nếu thân chưa đọc hết (`coyoteRequest.action(ActionCode.REQUEST_BODY_FULLY_READ, …)`) thì `action(ActionCode.DISABLE_SWALLOW_INPUT, null)` và đảm bảo kết nối bị đóng (`Connection: close` nếu response chưa commit). Kiểm chứng tên API trên đúng bằng javap của jar Tomcat đang dùng; có cách tương đương sạch hơn thì dùng, ghi lý do.
- Từ chối `Transfer-Encoding: chunked` cho request có thân: 411 `LENGTH_REQUIRED` (OkHttp luôn gửi Content-Length cho JSON và MultipartBody). Ghi vào api-contract.
- Lớp phòng thủ: `maxExtensionSize`/`maxTrailerSize` của connector nhỏ (≈ 256), hạ `server.tomcat.connection-timeout` xuống 5–8s nếu không làm hỏng test/tải tệp.
- Hạn tổng thời gian trong `GuardedServletInputStream` phải được kiểm cả khi đọc không trả dữ liệu (hoặc dựa vào Valve/411 ở trên – nói rõ chọn cách nào).
- Test (socket thô, RANDOM_PORT, `server.tomcat.threads.max=6`, `connection-timeout=2s`): 6 kết nối chunked kèm extension nhỏ giọt sau 401; 6 kết nối khai Content-Length rồi im sau 429 (đổi trần phút cho test); GET thăm dò phải được trả lời trong vài giây. Đo ĐỎ trước khi sửa. Sửa `backend/README.md:78` và `docs/api-contract.md:18` cho đúng hành vi thật.

**U3 (Medium) – `multipart/mixed` lách hạn 90s.** `RequestBodyGuardFilter.kt:147-153` chỉ kiểm tiền tố `multipart/`; `GuardedRequest.getParts()` (`:221-222`) gọi `super.getParts()` → Tomcat đọc luồng gốc, không qua bộ đếm/hạn. Sửa: chỉ nhận `multipart/form-data`, loại khác 415; `getParts()` không gọi `super` (ném lỗi hoặc trả phần đã parse); cân nhắc `spring.servlet.multipart.strict-servlet-compliance: true`. Test: `multipart/mixed` tới đường nộp đơn → 415; nhỏ giọt multipart/form-data bị cắt trong khoảng hạn + connection-timeout.

**U4 (Medium, khả dụng) – NAT dùng chung IP.** Lớp 60 sinh viên sau một IP Wi-Fi bị 429 hàng loạt (`check-in-per-minute: 20`/IP, `auth-per-minute: 10` áp cả `/api/auth/refresh`, 8 đồng thời/IP). Sửa:
- Endpoint đã xác thực: thêm bộ đếm theo `AuthUser.id` (filter đặt SAU Spring Security), trần IP cho endpoint đã xác thực nâng lên mức lưới đỡ (cấu hình được). Endpoint chưa xác thực (login) vẫn theo IP + theo username như hiện có.
- Tách `/api/auth/refresh` khỏi bộ đếm `auth` (đếm theo họ token/IP với ngưỡng riêng).
- Tùy chọn cấu hình `app.rate-limit.trusted-nat-cidrs` (mặc định rỗng) + hệ số nhân cho trần IP (cả trần phút lẫn trần đồng thời); IP lấy từ socket, không từ header.
- Test: 60 user khác nhau từ cùng IP check-in trong 1 phút → không bị 429 vì IP (với cấu hình mặc định mới hợp lý); 1 user spam vẫn bị 429; login brute-force từ 1 IP vẫn bị chặn như cũ. Ghi vào api-contract (kèm khuyến nghị app xử lý `Retry-After` + jitter).

**U6 (Low) – `.env` đè được biến "ghim".** Bỏ `env_file: .env` trong `backend/docker-compose.yml`; liệt kê đúng các bí mật/biến cần trong `environment:` bằng nội suy `${VAR:?thông báo}` (compose vẫn đọc `.env` để nội suy). Cập nhật `.env.example`, README; sửa chú thích sai "thắng mọi giá trị trong .env".

**U5 (Low) – Admin bị chặn bằng 409.** `user/UserService.kt:91-112`: thao tác admin (resetPassword, setEnabled) không được thua vì version: dùng `PESSIMISTIC_WRITE` hoặc UPDATE có điều kiện tăng `version` nhưng không kiểm version; bcrypt chạy TRƯỚC transaction; gán tường minh `lockedUntil`/`failedAttempts` để @DynamicUpdate luôn ghi. Test tất định: sinh viên spam updateProfile song song với admin resetPassword → admin luôn thành công, mật khẩu mới có hiệu lực, profile update sau đó vẫn không đảo ngược thao tác admin.

**F1 (Medium, lỗi chức năng – test-engineer bước 9 phát hiện) – `GET /api/admin/users` trả 500** khi không có `q`, `q` rỗng/toàn khoảng trắng, hoặc chỉ có `role`: `user/UserRepository.search` có `(:q is null or lower(u.username) like lower(concat('%', :q, '%')))`, tham số null không có kiểu → Postgres `function lower(bytea) does not exist`. Sửa: tách hai truy vấn (có/không có q) hoặc dùng Specification/Criteria trong service; vẫn chỉ dùng JPA/tham số, không nối chuỗi. Test có sẵn: `common/UserSearchWithoutQueryTest` (trong `common/SqlInjectionEndToEndTest.kt`, đang `@Disabled("PHÁT HIỆN...")`) → bỏ `@Disabled`, xác nhận đỏ rồi xanh. Cân nhắc phân trang nếu rẻ (ghi api-contract).

## Làm nếu rẻ
- **Thứ tự filter thật** (test-engineer xác nhận, `common/FilterOrderTest`): RateLimitFilter (HIGHEST+10) → ConcurrentRequestLimitFilter (+20) → RequestBodyGuardFilter (+30) → Spring Security → UploadConcurrencyFilter. Khi thêm bộ đếm theo user (U4) và Valve (U1), giữ `FilterOrderTest` xanh hoặc cập nhật nó có lý do.
- **`fields: null`**: `ErrorBody` serialize `"fields": null` ở mọi lỗi, trái `docs/api-contract.md` ("chỉ có ở VALIDATION_FAILED") → bỏ trường khi null (`@JsonInclude(NON_NULL)`), cập nhật `ErrorBodyContractTest` cho chặt.
- **`drainSmallLeftover`** (`RequestBodyGuardFilter.kt:262`): test-engineer đo không thấy khác biệt khi bỏ (JSON đệm 0–30000 byte, multipart epilogue 0–3000 byte). Sau khi làm U1 (Valve tắt đọc bỏ thân), xem lại: còn cần thì giữ kèm test chứng minh, không thì xóa.
- **U2**: không sửa được trọn trong ứng dụng. Ghi vào README mục "Hạn chế còn lại": cạn kết nối ở pha header; khuyến nghị `iptables connlimit` trong chain `DOCKER-USER` (kèm lệnh mẫu) hoặc proxy đệm nếu ra Internet; xem lại `max-connections`/`connection-timeout` cùng U1.
- **U7**: thêm dải vào `common/TextPatterns.kt` (SINGLE_LINE: U+180B–180F, U+17B4/17B5, Co U+E000–F8FF, noncharacter; MULTI_LINE: U+2061–2064, U+FFF9–FFFB, U+FEFF) + test.
- **U8**: `max(1, max/4)` khi max ≥ 2; `handleTimeout` nhả chỗ sau khi luồng ghi dừng (hoặc giải thích vì sao chấp nhận).
- **U9**: chỉ ghi chú trong api-contract: client phải tuần tự hóa cả logout cùng refresh.

## Không làm đợt này
R7, R10/M4, L2, L6, R12, mã hóa stream (người dùng chọn để sau).

## Ràng buộc
- Không đụng `app/`. Không commit. Không sửa V1–V5 (schema mới → V6). Comment và thông báo lỗi tiếng Việt. Không log IP/username thô hàng loạt, không log body.
- Cập nhật `docs/api-contract.md` TRƯỚC khi đổi hành vi API (411, 415 multipart không phải form-data, bộ đếm theo user, refresh tách riêng). Cập nhật `backend/README.md`.
- U1, U3, U4, U5, F1: xác nhận test mới ĐỎ trước khi sửa, XANH sau khi sửa (hoặc chứng minh không tái hiện được, kèm số đo).
- Cuối cùng: `cd backend && ./gradlew cleanTest test`, báo kết quả THẬT (tổng/đạt/trượt/skipped, đếm từ `build/test-results/test/*.xml`). Không để test đỏ; không `@Disabled` thêm để che lỗi. Chạy thêm `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew test --tests '*AttendanceSecurityTest*'`. Chạy các lớp test đồng thời/thời gian mới viết hoặc bị ảnh hưởng 3 lần liên tiếp, phải xanh cả 3.
- Chạy compose thật như bước 8 (sao `backend/` không kèm build/.gradle/nginx sang `/tmp/claude-1000/s/287825329582/scratchpad/compose-test/`, `KSTUDY_CA_DIR` trong scratchpad, KHÔNG tạo `.env`/chứng chỉ trong repo; với U6 thì tạo `.env` TRONG bản sao): kiểm kịch bản U1 (chunked → 411; CL khai rồi im sau 401 không giữ luồng quá vài giây), multipart/mixed → 415, compose khởi động được khi thiếu biến bắt buộc thì báo lỗi rõ, upload/tải tệp bình thường vẫn chạy, RestartCount = 0. Xong `docker compose down -v`.

## Báo cáo
Với MỖI mã (U1, U3, U4, U5, U6, F1 và mục "làm nếu rẻ" đã làm): sửa thế nào (file:dòng), test nào chứng minh, đã xác nhận đỏ trước chưa (hoặc số đo nếu không tái hiện được). Cái chưa làm và lý do. File tạo/sửa. Có migration mới không. Kết quả test và kết quả compose thật.
