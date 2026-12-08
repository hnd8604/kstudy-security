# Yêu cầu giao cho agent test-engineer – Bước 7: làm nốt 5a + rà test của bước 6 (bỏ Nginx, sửa lần 3)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`. Bước 6 (backend-dev) vừa bỏ Nginx (Spring Boot tự chạy HTTPS, profile `tls`, `application-tls.yml`, cổng quản trị 8081 chỉ nghe 127.0.0.1) và sửa S2, S4, S6, R3, S9, S8, @Email Cf, S7, S10, R13, handleOther. Hiện trạng: `cd backend && ./gradlew cleanTest test` → xem số liệu mới nhất trong `.claude/TIEN-DO.md` mục "Trạng thái" (1 skipped là L2, cố ý). Thư mục `backend/nginx/` có thể còn trên đĩa nhưng KHÔNG còn được dùng – bỏ qua nó.

**Song song với bạn, agent security-auditor đang đọc code chính trong `backend/`. TUYỆT ĐỐI KHÔNG sửa (kể cả tạm thời) file nào ngoài `backend/src/test`.** Mutation làm trên bản sao: `rsync -a --exclude build --exclude .gradle --exclude nginx /home/hnd/Documents/kstudy-security/backend/ /tmp/claude-1000/s/468410005617/scratchpad/mut/`, gỡ phần sửa và chạy gradle TRONG bản sao. Test mới/sửa viết vào cây thật (`backend/src/test`) và đồng bộ sang bản sao khi cần. Code chính được chụp checksum (`.claude/prompts/main-sums-after-buoc6.txt`) và sẽ bị so lại sau khi bạn xong.

**Lần trước (bước 5a) bị dừng giữa chừng.** 9 file test của lần đó đã có (backend-dev bước 6 sửa vài file cho khớp hành vi mới): `auth/LoginLockLifecycleTest.kt`, `common/RateLimitPathCoverageTest.kt`, `common/RateLimitKeyCapTest.kt`, `common/TextPatternsTest.kt`, `leave/LeaveDownloadConcurrencyTest.kt`, `leave/LeaveTextCharsetTest.kt`, `leave/LeaveSubmitInProgressTest.kt`, `leave/LeaveListAuditEdgeTest.kt`, `leave/LeaveSubmitLockDeterministicTest.kt`. Đọc, giữ, hoàn thiện; đừng viết trùng. Yêu cầu gốc của 5a ở `.claude/prompts/buoc5a-test-engineer.md` (Việc 1 + Việc 2) – vẫn làm, trừ những mục đã lỗi thời vì bước 6 (ví dụ "trần khóa đầy → 429" nay là fail-open; Cf nay chỉ chặn bidi/U+2028/2029; semaphore tải nay giữ tới khi ghi xong).

Test mới của bước 6 (dưới `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`): common/RateLimitOverflowWarningTest, common/UploadConcurrencyFilterTest, common/ClientIpSpoofingTest (thay TrustedProxyTest), auth/LoginOverwriteRaceTest, auth/LoginUnknownUserAuditTest, auth/RefreshRotationRaceTest, leave/LeaveDownloadStreamingTest, tls/{TestCertificates,TlsTestBase,TlsServerTest,TlsManagementRateLimitTest,TlsFailFastListenerTest}.

## Việc 1: mutation trên bản sao
backend-dev đã xác nhận đỏ-trước-xanh-sau cho S2, S4, S6, S9, S10, @Email, S8, handleOther, UploadConcurrencyWiring. CHƯA xác nhận, làm cho từng mục, báo đỏ/xanh; mục nào không đỏ thì làm chặt test trong cây thật:
- Từ bước 4 (còn nợ của 5a): R5 (bỏ audit LEAVE_LISTED / ghi lý do vào metadata), IPv6 /64 (quay về đếm theo địa chỉ đầy đủ), NUL/ký tự điều khiển (bỏ @Pattern ở một DTO cụ thể), R7 (try-lock → lock chờ; kể cả bỏ hẳn khóa advisory: các test song song M1 có còn đỏ không), R11 (bỏ một @PreAuthorize), R14 (log lại message chi tiết).
- Từ bước 6: TLS (thêm `TLSv1.1` hoặc một cipher CBC vào `application-tls.yml` → test có đỏ không), HSTS (tắt header), fail-fast (bỏ `TlsFailFastListener` / `APP_TLS_REQUIRED`), tin lại header proxy (`forward-headers-strategy: native` hoặc `framework`), cổng quản trị (đổi address sang 0.0.0.0 hoặc expose thêm endpoint actuator: có test nào bắt không), semaphore upload (bỏ release trong finally), S7 (đưa bcrypt vào lại transaction: có test nào bắt được không; nếu không đo được rẻ thì ghi lý do).

## Việc 2: lỗ hổng chưa có test
1. **Thân request chậm** (backend-dev SUY RA, chưa đo): client gửi body upload 1 byte mỗi ~(connection-timeout − 1) giây giữ một luồng Tomcat bao lâu? Viết test RANDOM_PORT (socket thô) đo thật, hoặc ít nhất kiểm hành vi với timeout rút ngắn trong test (ví dụ 2s). Ghi kết quả đo vào báo cáo và (nếu có) một test khẳng định hành vi hiện tại.
2. **Streaming tải tệp chập chờn**: bước 6 có 1 lỗi test chập chờn do gọi `mockMvc.perform` trên endpoint tải tệp mà không `completeAsync()` (đã sửa ở `LeaveUploadAttackTest`). Rà toàn bộ test gọi endpoint tải tệp: chỗ nào kiểm thân/header mà không chờ async thì sửa. `db/AppRoleRuntimeTest.kt:101` chỉ kiểm status của lượt dispatch đầu: làm cho nó chờ xong và kiểm thân tệp (đọc tệp qua role `kstudy_app` thật sự chạy hết).
3. Chạy các lớp test phụ thuộc thời gian/đồng thời (LeaveDownloadStreamingTest, UploadConcurrencyFilterTest, LoginOverwriteRaceTest, RefreshRotationRaceTest, *Race*, *Concurrency*, tls/*) **3 lần liên tiếp**; lớp nào lúc xanh lúc đỏ thì làm cho tất định (latch, không sleep đoán mò).
4. S6 fail-open: sau khi tràn, khóa đã có vẫn bị giới hạn đúng; khóa mới không bị chặn; sang cửa sổ mới thì đếm lại bình thường; cảnh báo không chứa IP/username thô.
5. S9: nhãn `unknown:<hmac>` không đảo ngược được bằng cách tra bảng đơn giản (dùng khóa HMAC, không phải SHA-256 trần); hai username khác nhau → nhãn khác nhau; username tồn tại không bị đổi cách ghi.
6. S8: emoji ZWJ, U+00AD, U+200B, tiếng Việt dựng sẵn/tổ hợp qua được ở trường nhiều dòng; bidi (U+202E, U+2066–2069), U+2028/2029, surrogate lẻ bị chặn ở đúng trường.

## Ràng buộc
- Chỉ sửa/thêm file trong `backend/src/test` (cây thật). Phát hiện lỗi thật trong code chính: test `@Disabled("PHÁT HIỆN: ...")` + báo cáo (mức độ, vị trí, cách tái hiện).
- Không đụng app/. Không commit. Tên test/comment tiếng Việt.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` TRONG CÂY THẬT, báo kết quả THẬT (tổng/đạt/trượt/skipped). Xóa bản sao `mut/` khi xong.

## Báo cáo
Việc 1: bảng mutation → đỏ/xanh → test đã làm chặt. Việc 2: từng mục → test (file + tên) hoặc lý do không làm, kèm số đo của mục 1. Phát hiện mới. File đã tạo/sửa. Kết quả test.
