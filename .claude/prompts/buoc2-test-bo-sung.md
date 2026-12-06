# Yêu cầu giao cho agent test-engineer – Bước 2: test bổ sung sau khi sửa lỗi bảo mật

Đọc CLAUDE.md trước. Bước 1 (backend-dev) vừa sửa H1, M1–M4, L1, L3, L4, L5, lỗi page quá lớn, kiểm tra role TEACHER trong `LeaveRequestService.review()` và vài mục Info. Xem bảng "Phát hiện bảo mật chưa xử lý" và mục "Đã xong" trong `.claude/TIEN-DO.md`. Hiện trạng: `cd backend && ./gradlew cleanTest test` → 95 test, 94 đạt, 1 skipped (test L2 "hai tep tren dia bi doi cho...", CỐ Ý giữ `@Disabled`).

backend-dev ĐÃ viết các test sau (nằm trong `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/`):
- `common/{IpAddressesTest,RateLimitSpoofingTest,TrustedProxyTest}`, `auth/LoginUsernameRateLimitTest`, `audit/AuditIpTest`
- `leave/{LeaveLimitsTest,LeaveAccessAuditTest,LeaveReviewConsistencyTest,LeaveDownloadRateLimitTest}`
- `attendance/SessionAutoCloseTest`, `attendance/AttendanceSecurityTest` (test XFF dài 100 ký tự)
- `db/{AppRolePrivilegesTest,AppRoleRuntimeTest}`

## Việc 1: rà độ mạnh của các test trên (với tư cách kẻ tấn công)
Với mỗi file: test có thực sự đỏ nếu bỏ phần sửa tương ứng không? Assert có quá lỏng không (chỉ kiểm mã HTTP mà không kiểm DB/audit/file trên đĩa)? Test song song có thật sự chạy đồng thời (CountDownLatch/barrier) hay tuần tự? Sửa cho chặt nếu yếu. Với ít nhất các test bảo vệ H1, M1 (race hạn mức), M4, L5: tạm thời gỡ phần sửa trong code chính để xác nhận test đỏ, rồi HOÀN NGUYÊN code chính đúng như cũ (kiểm bằng `git diff`/so sánh nội dung, vì backend/ chưa commit nên hãy sao lưu file trước khi gỡ).

## Việc 2: lấp các lỗ hổng chưa có test
1. Rate limit login theo username: không thể dùng để khóa người khác vô hạn ngoài cửa sổ 1 phút (sau cửa sổ thì đăng nhập đúng được lại); username rất dài/Unicode/ký tự điều khiển không làm 500 và không phình bộ nhớ khóa vô hạn (nếu có giới hạn số khóa thì test; nếu không có thì ghi vào báo cáo là phát hiện).
2. Hạn mức dung lượng: gửi đồng thời nhiều đơn ở NHIỀU lớp khác nhau của cùng sinh viên vẫn không vượt tổng byte/30 ngày; đơn bị từ chối vẫn tính vào hạn mức; sinh viên A dùng hết hạn mức không ảnh hưởng sinh viên B.
3. `LEAVE_VIEWED`: xem bởi giảng viên lớp và ADMIN đều ghi; chủ đơn xem thì KHÔNG ghi; người không có quyền (404) thì không ghi dòng LEAVE_VIEWED giả. Metadata audit không chứa lý do/ghi chú/tên tệp.
4. `LEAVE_ATTACHMENT_DOWNLOADED`: không chứa tên tệp; tải bị từ chối (IDOR → 404) không ghi dòng "đã tải".
5. `DataIntegrityViolation` trong submit: vi phạm ràng buộc khác `uq_leave_one_pending_*` không bị báo nhầm là LEAVE_ALREADY_PENDING (nếu dựng được tình huống).
6. Trần page: `page=10000` OK, `page=10001` → 400 INVALID_PAGE, `page=-1`, `size=100000`, giá trị không phải số → không 500; áp dụng cho cả endpoint audit.
7. Role check `review()`: ADMIN gọi qua HTTP (không chỉ gọi thẳng service) → bị chặn, không thay đổi DB, không ghi audit duyệt.
8. Cửa sổ ngày: +60 ngày OK, +61 bị từ chối; đơn gắn phiên cũ hơn 30 ngày bị từ chối; biên múi giờ Asia/Ho_Chi_Minh quanh nửa đêm nếu có liên quan.
9. M2 (tùy chọn, chỉ nếu làm được gọn): chứng minh connection DB được trả trước khi đọc tệp (ví dụ pool nhỏ + nhiều lượt tải đồng thời không làm cạn pool cho request khác).

## Ràng buộc
- Chỉ sửa/thêm file test (và `src/test/resources`). KHÔNG sửa code chính trong `src/main` (trừ khi tạm gỡ để kiểm test đỏ rồi hoàn nguyên y nguyên). Nếu test mới phát hiện lỗi thật trong code chính: KHÔNG sửa code, KHÔNG `@Disabled` để che; để test đó đỏ chỉ khi bạn chắc chắn đó là lỗi, và báo rõ trong báo cáo (vị trí, cách tái hiện, mức độ). Tốt hơn: đánh `@Disabled("PHÁT HIỆN: ...")` với lý do rõ ràng VÀ liệt kê trong báo cáo để bước sau sửa – chọn cách này để giữ build xanh.
- Không đụng app/. Không commit. Không sửa migration.
- Tên test và comment bằng tiếng Việt như các test hiện có.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` và báo kết quả THẬT (tổng / đạt / trượt / skipped).

## Báo cáo
- Việc 1: test nào đã xác nhận đỏ khi gỡ phần sửa, test nào đã làm chặt hơn và vì sao. Xác nhận code chính đã hoàn nguyên (không còn diff ngoài ý muốn trong src/main).
- Việc 2: từng mục 1–9: test nào (file + tên test), hoặc lý do không làm.
- Phát hiện mới (nếu có): mức độ, vị trí, cách tái hiện.
- File đã tạo/sửa. Kết quả test.
