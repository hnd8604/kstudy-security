# Yêu cầu giao cho agent backend-dev – Bước 12: sửa lần 6 (sau /code-review + /security-review, 06/12/2026)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`: bảng "Phát hiện bảo mật chưa xử lý" có vị trí và hướng sửa của W1–W4, X1–X6, V2.

**LÀM TRÊN BẢN SAO, KHÔNG PHẢI CÂY CHÍNH:** thư mục làm việc là `/tmp/claude-1000/s/047285552052/scratchpad/b12/` (bản sao đầy đủ
của `backend/`, không có build/). Mọi sửa, mọi lệnh gradle chạy ở đó (`cd /tmp/claude-1000/s/047285552052/scratchpad/b12 && ./gradlew ...`).
KHÔNG sửa, KHÔNG chạy gradle trong `/home/hnd/Documents/kstudy-security/backend/` (một agent khác đang đo tốc độ test ở đó;
người điều phối sẽ chép tệp của bạn về sau). Ngoại lệ: được sửa `/home/hnd/Documents/kstudy-security/docs/api-contract.md` trực tiếp.
Không commit. Không đụng app/. Không sửa migration có sẵn (V1–V5); cần schema thì V6__*.sql mới.

Bối cảnh: chỉ demo trên máy cá nhân/LAN. Ưu tiên tốc độ: chạy test có mục tiêu (`--tests ...`) cho phần mình sửa và các test lân cận;
KHÔNG chạy toàn bộ bộ test (người điều phối chạy một lần sau khi gộp). Mỗi sửa có test chứng minh đỏ-trước (chạy test mới trên code cũ
→ đỏ, rồi xanh sau sửa; ghi lại tên test và kết quả cả hai lần).

## Phải sửa
- **W1 (Medium)** `device/DeviceService.kt:26-34`: chỉ tự kích hoạt máy khi user CHƯA TỪNG có thiết bị nào (kể cả REVOKED); còn lại PENDING.
  Test: thu hồi → đăng ký máy mới = PENDING, check-in bằng máy đó bị từ chối (403 DEVICE_NOT_REGISTERED hoặc mã hiện có tương ứng).
  Cập nhật api-contract.
- **X6 (Low)** `device/DeviceService.kt:71`: thu hồi thiết bị không ACTIVE/PENDING (đã REVOKED) → 409 với mã rõ ràng, không ghi audit lần nữa.
- **X2 (Medium)** `auth/AuthService.kt:164-166`: đổi mật khẩu sai mật khẩu hiện tại → transaction ngắn giống `recordFailedPassword`: tăng bộ
  đếm sai, khóa theo ngưỡng như đăng nhập, ghi audit (thêm AuditAction `PASSWORD_CHANGE_FAILED` nếu enum lưu dạng chuỗi; nếu là cột có
  ràng buộc CHECK/enum DB thì cần V6). Không log mật khẩu. Test: N lần sai → tài khoản bị khóa như đăng nhập; mỗi lần sai có 1 dòng audit.
- **X3 (Low, luật CLAUDE.md)** `attendance/CheckInService.kt:154`: MỌI check-in bị từ chối (mọi ApiException trong processCheckIn, kể cả
  404 không thuộc lớp, INVALID_PIN, SESSION_CLOSED, LOCATION_*, ALREADY_CHECKED_IN, CODE_REQUIRED) ghi audit CHECKIN_REJECTED kèm mã lý do.
  Audit không được làm hỏng/đổi mã phản hồi (ghi ở transaction riêng như hiện có cho SUSPICIOUS). Không ghi tọa độ thô.
  Test: ít nhất INVALID_PIN và 404 không thuộc lớp sinh dòng audit; phản hồi vẫn như cũ.
- **X1 (Medium)** đua giữa đóng phiên và check-in chưa commit (`attendance/SessionService.kt:171-173`, `CheckInService.kt:91,106`):
  check-in lấy dòng phiên bằng khóa chia sẻ (PESSIMISTIC_READ / FOR SHARE) trước khi kiểm + ghi, để closeInternal (FOR UPDATE) chờ;
  hoặc ghi ABSENT bằng `INSERT … ON CONFLICT DO NOTHING` (query có tham số). Chọn cách ít rủi ro, nói rõ. Kiểm cùng kiểu lỗi ở
  `SessionService.adjust` và `leave/LeaveRequestService.review:293-298` (findForUpdate trả null không khóa được gì) – nếu xác nhận thì sửa
  (upsert hoặc bắt vi phạm unique rồi đọc lại); nếu không xác nhận thì giải thích. Test đua có tính quyết định nếu được (latch), không dựa sleep.
- **W2 (Low)** `attendance/CheckInService.kt:146`: bỏ số mét chính xác khỏi thông báo OUT_OF_RANGE (không làm lộ khoảng cách). Cập nhật test đang assert chuỗi.
- **X5 (Low)** `user/UserService.kt:60` + `UserRepository`: escape `\`, `%`, `_` trong q, thêm `ESCAPE '\'` vào LIKE. Test `q="_"` không trả mọi user.
- **V2 (Medium khi có trusted-nat-cidrs)** `common/ConcurrencyLimits.kt:142`, `common/NatPolicy.kt:230`: trần ĐỒNG THỜI theo IP với NAT kẹp
  `min(max-concurrent * scale, threads.max / 2)` (đọc threads.max từ cấu hình server.tomcat); KHÔNG nhân bucket AUTH và TOKEN (login/refresh/logout)
  theo hệ số NAT. Test: IP trong dải tin cậy không vượt threads.max/2 request đồng thời; bucket AUTH/TOKEN không được nhân. README ghi chú.

## Không làm đợt này
V3, V4–V7, W3, W4, U2, U9, R7, R10/M4, L2, L6, R12.

## Báo cáo cuối (tiếng Việt)
Danh sách TẤT CẢ tệp đã thêm/sửa trong bản sao (đường dẫn tương đối từ backend/), mỗi mục: đã sửa thế nào, test đỏ-trước/xanh-sau (tên test),
thay đổi hành vi cho app Android (nếu có). Các test đã chạy và kết quả. Có V6 hay không.
