# Yêu cầu giao cho agent test-engineer – Bước 5a: rà test của đợt sửa lần 2

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng R1–R14 và mục "Đã xong"). Bước 4 (backend-dev) vừa sửa R1–R9, R11, R13, R14 và 3 phát hiện Low của bước 2. Hiện trạng: `cd backend && ./gradlew cleanTest test` → 159 test, 158 đạt, 1 skipped (L2, cố ý). Test với pool 1 connection (`SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew test --tests '*AttendanceSecurityTest*'`) → 13/13 đạt.

**Song song với bạn, agent security-auditor đang đọc code chính trong `backend/`. Vì vậy TUYỆT ĐỐI KHÔNG sửa (kể cả tạm thời) file nào trong `backend/src/main`, `backend/nginx`, `backend/docker*`, `backend/Dockerfile`, `backend/scripts`.** Để kiểm test đỏ khi gỡ phần sửa (mutation), hãy sao chép: `rsync -a --exclude build --exclude .gradle /home/hnd/Documents/kstudy-security/backend/ /tmp/claude-1000/s/140413716849/scratchpad/mut/` rồi gỡ phần sửa và chạy gradle TRONG bản sao đó. Test mới/sửa thì viết vào cây thật (`backend/src/test`) và đồng bộ sang bản sao khi cần.

Test mới của bước 4 (dưới `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`): attendance/CheckInPoolTest, attendance/SessionOpenRaceTest, auth/LoginLockConcurrencyTest, common/RateLimitPathEvasionTest, common/GlobalExceptionHandlerTest, crypto/CryptoServiceBytesTest, leave/LeaveListAuditTest, leave/LeaveDownloadConcurrencyTest, leave/LeaveSubmitInProgressTest, security/PreAuthorizeCoverageTest. Test bị sửa: FixedWindowRateLimiterTest, RateLimitIpv6Test, IpAddressesTest, LoginRateLimitWindowTest, AppRolePrivilegesTest, LeaveAbuseTest, LeaveDownloadPoolTest, LeaveRaceConditionTest, LeaveLimitsTest, LeaveQuotaIsolationTest.

## Việc 1: mutation trên bản sao
backend-dev đã xác nhận đỏ cho R1, R2, R4, R8. CHƯA xác nhận: R3 (semaphore: bỏ tryAcquire, quên release trong finally), R5 (bỏ audit LEAVE_LISTED / ghi lý do vào metadata), IPv6 /64 (quay về đếm theo địa chỉ đầy đủ), trần số khóa (bỏ trần), NUL/ký tự điều khiển (bỏ @Pattern ở một DTO cụ thể, ví dụ leave reason), R7 (đổi try-lock về lock chờ), R11 (bỏ một @PreAuthorize), R14 (log lại message chi tiết). Làm cho từng mục, báo đỏ/xanh; mục nào không đỏ thì làm chặt test trong cây thật.

Đặc biệt xem lại: các test song song M1 (LeaveLimitsTest, LeaveQuotaIsolationTest, LeaveRaceConditionTest) đã bị NỚI sang bất biến "không vượt hạn mức, số đơn tạo được 1..hạn mức" vì có 409 LEAVE_SUBMIT_IN_PROGRESS – kiểm xem mutation "bỏ hẳn khóa advisory" còn làm chúng đỏ không (trên bản sao). Nếu không đỏ nữa thì thêm test bắt được (ví dụ tách: gọi trực tiếp service với khóa bị giữ, hoặc cho các lượt gửi lặp lại khi gặp 409 đến khi hết hạn mức rồi kiểm tổng).

## Việc 2: lỗ hổng chưa có test
1. Lọc `%` trong path (R2): query string có `%` vẫn qua; path chứa `%2F`, `%2e%2e`; dạng chữ hoa/thường; `HEAD`/`OPTIONS`; endpoint actuator.
2. Trần số khóa khi đầy: người dùng hợp lệ bị 429 tối đa đến hết cửa sổ rồi dùng lại được; không rò bộ nhớ qua nhiều cửa sổ.
3. Semaphore R3 khi client hủy giữa chừng / exception trong lúc ghi response: chỗ được nhả.
4. Ký tự điều khiển: xuống dòng/tab hợp lệ trong trường nhiều dòng vẫn được; emoji, chữ tiếng Việt có dấu (tổ hợp và dựng sẵn) không bị chặn nhầm (Cf chặn cả ZWJ của emoji ghép – ghi lại nếu đó là hành vi hiện tại, đánh giá có chấp nhận được không).
5. R4: sau khi bị khóa và hết hạn khóa, bộ đếm bắt đầu lại đúng; đăng nhập đúng trong lúc có lượt sai đồng thời không làm khóa sai.
6. R5: `LEAVE_LISTED` không chứa dữ liệu nhạy cảm kể cả khi lọc theo status; phân trang ngoài phạm vi không ghi id rác.

## Ràng buộc
- Chỉ sửa/thêm file trong `backend/src/test` (cây thật). Không sửa code chính ở cây thật. Phát hiện lỗi thật trong code chính: test `@Disabled("PHÁT HIỆN: ...")` + báo cáo (mức độ, vị trí, cách tái hiện).
- Không đụng app/. Không commit. Tên test/comment tiếng Việt.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` TRONG CÂY THẬT và báo kết quả THẬT. Xóa bản sao `mut/` khi xong.

## Báo cáo
Việc 1: bảng mutation → đỏ/xanh → test đã làm chặt. Việc 2: từng mục → test (file + tên) hoặc lý do không làm. Phát hiện mới. File đã tạo/sửa. Kết quả test.
