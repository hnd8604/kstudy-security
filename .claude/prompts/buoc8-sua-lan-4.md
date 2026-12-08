# Yêu cầu giao cho agent backend-dev – Bước 8: sửa lần 4 (sau review bước 7b)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`: bảng "Phát hiện bảo mật chưa xử lý (theo review bước 7b)" có vị trí và hướng sửa chi tiết của T1–T12. Hiện trạng test: xem mục "Trạng thái" trong TIEN-DO. Toàn bộ `backend/` chưa commit. Không còn Nginx (Spring Boot tự chạy HTTPS, profile `tls`). Thư mục `backend/nginx/` có thể còn trên đĩa nhưng không được dùng: KHÔNG thử xóa, bỏ qua nó. Đường dẫn code tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.

> **Chạy lại (lần trước bị dừng lúc 05/12/2026 23:10 khi người dùng tắt máy).** Lần trước mới viết test, CHƯA sửa dòng nào trong code chính (checksum `src/main`… vẫn khớp `.claude/prompts/main-sums-after-buoc6.txt`). 6 file test đã có (biên dịch được, chưa chạy xong, dự kiến ĐỎ trên code hiện tại) dưới `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`: `common/RequestBodyLimitTest.kt` (T1), `common/ConcurrentRequestLimitTest.kt` (T2), `common/SlowRequestBodyTest.kt` (đã bỏ 2 `@Disabled` PHÁT HIỆN – T2), `leave/UploadAbuseTest.kt` (T3), `auth/AccountUpdateRaceTest.kt` (T4), `common/TextPatternsTest.kt` (T6). Đọc, giữ, hoàn thiện, đừng viết trùng; chạy để xác nhận chúng ĐỎ đúng lý do, rồi mới sửa code.

## Phải sửa

**T1 (High) – Body JSON không giới hạn → OOM → JVM thoát → restart lặp.** Đã xác nhận: không có giới hạn body nào trong `src/main`; jackson-core 3.1.8 `DEFAULT_MAX_STRING_LEN = 100_000_000`, `DEFAULT_MAX_DOC_LEN = -1`. Sửa:
- Filter chạy TRƯỚC Spring Security (cạnh `RateLimitFilter`): request không phải multipart có `Content-Length` > giới hạn (cấu hình được, mặc định 64 KB) → 413 (mã lỗi JSON theo `docs/api-contract.md`, ví dụ `BODY_TOO_LARGE`) + `Connection: close`, không đọc body. Không có Content-Length (chunked) → bọc `getInputStream()`/`getReader()` bằng bộ đếm, vượt giới hạn thì ném ngoại lệ map sang 413.
- Thêm lớp phòng thủ thứ hai cho Jackson: `StreamReadConstraints` (maxDocumentLength ≈ giới hạn trên, maxStringLength ≈ 16 000) qua customizer của Spring Boot 4 / Jackson 3.
- Test: POST `/api/auth/login` với body 1 MB (có Content-Length) → 413; chunked 1 MB → 413; body bình thường vẫn qua; multipart upload hợp lệ 5 MB không bị ảnh hưởng. Đo đỏ trước khi sửa.
- Sửa `backend/README.md:71` (cột "Còn thiếu gì" đang trống là sai).

**T2 (Medium; người dùng chọn SỬA) – Body chậm chiếm hết 50 luồng Tomcat.** Sửa:
- Giới hạn số request đang xử lý ĐỒNG THỜI theo IP kết nối (cấu hình được, mặc định 8; cổng quản trị không áp), vượt → 429 ngay, không xếp hàng; nhả trong `finally` và cả khi request chuyển sang async (StreamingResponseBody tải tệp: tính tới khi ghi xong hoặc nhả lúc bắt đầu async, chọn cách nhất quán và giải thích). Có trần số khóa như RateLimitFilter.
- Hạn TỔNG thời gian đọc body: bọc InputStream đo tổng thời gian từ byte đầu (JSON ≈ 10s, multipart ≈ 60–120s, cấu hình được); quá hạn → ngắt (ném lỗi, đóng kết nối). Lưu ý multipart được DispatcherServlet phân tích trước controller (xem T3): wrapper phải bao được cả đường đó.
- `server.tomcat.max-swallow-size` nhỏ (0 hoặc vài KB) để request bị từ chối đóng kết nối thay vì đọc bỏ trên luồng worker.
- Test: socket thô (RANDOM_PORT, timeout rút ngắn trong test) nhỏ giọt body → bị ngắt trong hạn tổng; mở > 8 request treo từ cùng IP → request thứ 9 nhận 429; IP khác vẫn được phục vụ.
- **test-engineer bước 7 đã ĐO THẬT** (Tomcat thật, connection-timeout=2s, 1 byte mỗi 1–1,9s): upload có token giữ luồng + chỗ upload ≥45s (chỉ nhả khi client đóng); login JSON giữ luồng ≥10s; POST không token CL=500000 trả 401 sau 6ms nhưng vẫn giữ luồng đọc bỏ ≥10s; threads.max=6 với 6 kết nối chậm → GET thường không có phản hồi trong 6s. Hai test `@Disabled("PHÁT HIỆN: ...")` trong `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/common/SlowRequestBodyTest.kt` (dòng ~134 và lớp `SlowBodyThreadStarvationTest` dòng ~174) chính là T2: **bỏ `@Disabled`, chúng phải XANH sau khi sửa** (đã đỏ đúng trên code hiện tại – không cần viết trùng; được làm chặt thêm nhưng không được nới). Có thể cân nhắc thêm `connectionUploadTimeout` + `disableUploadTimeout=false` của Tomcat (qua `WebServerFactoryCustomizer`) nếu hợp với thiết kế, nhưng hạn tổng thời gian vẫn là yêu cầu chính.

**T3 (Medium) – Kẻ chưa đăng nhập giữ chỗ upload.** `UploadConcurrencyFilter` chỉ áp cho POST khớp `^/api/classes/\d+/leave-requests$`; multipart tới đường khác → 415 trước khi DispatcherServlet phân tích (hoặc `spring.servlet.multipart.resolve-lazily: true` – nếu dùng thì kiểm lại rằng giới hạn kích thước vẫn áp trước code của ta); thêm trần 1 chỗ/người dùng (theo AuthUser.id) ngoài trần toàn hệ thống – lưu ý filter chạy trước hay sau Security quyết định có AuthUser hay không, chọn đúng chỗ. Sửa comment sai ở `UploadConcurrencyFilter.kt:301-303`. Test: multipart nhỏ giọt tới `/api/auth/login` không giữ chỗ upload; 1 người dùng mở 2 upload song song → lượt 2 nhận 429.

**T4 (Medium) – S4 còn đường khác.** `changePassword`, `updateProfile`, `resetPassword`, `setEnabled` không được ghi đè cả dòng `users` từ entity cũ. Chọn MỘT cách nhất quán: `@DynamicUpdate` + `@Version` (cần V5 thêm cột version; xung đột → 409 mã lỗi mới trong api-contract) hoặc UPDATE có điều kiện (`… WHERE id=:id AND password_hash=:old AND enabled RETURNING id`) cho changePassword + khóa dòng PESSIMISTIC_WRITE cho thao tác admin. bcrypt của changePassword chạy NGOÀI transaction. Test xen kẽ tất định (giống `auth/LoginOverwriteRaceTest`): admin disable/reset chen giữa lúc changePassword/updateProfile đang chạy → kết quả admin không bị đảo ngược, không cấp token mới cho tài khoản đã bị vô hiệu. Đo đỏ trước khi sửa.

## Làm nếu rẻ
- **T5**: trần 1–2 chỗ tải/người dùng trước semaphore chung; giữ riêng 1 chỗ cho TEACHER/ADMIN nếu đơn giản.
- **T6**: `TextPatterns`: MULTI_LINE chặn thêm Cs, U+E0000–E007F, U+200E/U+200F/U+061C; SINGLE_LINE chặn thêm U+3164, U+115F, U+1160, U+FFA0, U+2800, U+034F, U+FE00–FE0F, U+E0100–E01EF; chuỗi rỗng sau khi bỏ khoảng trắng/ký tự vô hình → 400. Giữ emoji ZWJ, tiếng Việt dựng sẵn/tổ hợp qua được (test hiện có).
- **T9**: nhả chỗ tải cả trong onCompletion/onTimeout/onError của async (close idempotent).
- **T10**: bổ sung bộ đệm TLS vào phép tính RAM, hoặc hạ `max-connections` (~300) cho khớp.
- **T11**: ENTRYPOINT thêm `-Djdk.tls.rejectClientInitiatedRenegotiation=true`; ghim các biến `MANAGEMENT_*` (address, port, exposure) trong `environment:` của compose như biến TLS.
- **T12**: `TokenService.revoke` nguyên tử (UPDATE … WHERE revoked=false). Ghi chú trong `docs/api-contract.md`: client phải tuần tự hóa refresh (2 refresh song song → thu hồi cả họ).
- **T7, T8** (tài liệu/script): `gen-certs.sh` kiểm `getent passwd 10001` → cảnh báo rõ; README ghi yêu cầu Docker Engine rootful trên Linux (rootless/Docker Desktop/kết nối localhost dồn IP về gateway, ảnh hưởng rate limit theo IP).

## Không làm lần này
R7, R10/M4, L2, L6, R12, mã hóa dạng stream.

## Ràng buộc
- Không đụng `app/`. Không commit. Không sửa V1–V4 (schema mới → V5). Comment và thông báo lỗi tiếng Việt. Không log IP/username thô hàng loạt, không log body.
- Cập nhật `docs/api-contract.md` TRƯỚC khi đổi hành vi API (413 body quá lớn, 429 quá số request đồng thời/IP và upload/người dùng, 415 multipart sai chỗ, 409 xung đột cập nhật nếu có, luật ký tự mới). Cập nhật `backend/README.md` (bảng cơ chế, mục "Lớp bảo vệ thay Nginx", hạn chế còn lại).
- T1, T2, T3, T4: xác nhận test mới ĐỎ trước khi sửa, XANH sau khi sửa.
- Cuối cùng: `cd backend && ./gradlew cleanTest test`, báo kết quả THẬT (tổng/đạt/trượt/skipped). Không để test đỏ; không `@Disabled` thêm để che lỗi. Chạy thêm `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew test --tests '*AttendanceSecurityTest*'`. Chạy các lớp test đồng thời/thời gian mới viết 3 lần liên tiếp, phải xanh cả 3.
- Chạy compose thật như bước 6 (sao `backend/` không kèm build/.gradle/nginx sang `/tmp/claude-1000/s/468410005617/scratchpad/compose-test/`, `KSTUDY_CA_DIR` trong scratchpad, KHÔNG tạo `.env`/chứng chỉ trong repo): kiểm POST login 80 MB → 413 nhanh và container KHÔNG restart (`docker inspect` RestartCount = 0, RAM ổn); nhỏ giọt body bị ngắt; 9 request treo cùng IP → 429; upload/tải tệp bình thường vẫn chạy. Xong `docker compose down -v`.

## Báo cáo
Với MỖI mã (T1–T4, và mục "làm nếu rẻ" đã làm): sửa thế nào (file:dòng), test nào chứng minh, đã xác nhận đỏ trước chưa. Cái chưa làm và lý do. File tạo/sửa. Kết quả test và kết quả compose thật.
