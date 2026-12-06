# Yêu cầu giao cho agent backend-dev – Bước 13: sửa lần 7 (V7, V3) – 06/12/2026

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng "Phát hiện bảo mật chưa xử lý": V3, V7).

**LÀM TRÊN BẢN SAO:** `/tmp/claude-1000/s/047285552052/scratchpad/b13/` (bản sao đầy đủ của `backend/` tại commit `d112284`).
Mọi sửa và mọi lệnh gradle chạy ở đó. KHÔNG sửa/chạy gradle trong `/home/hnd/Documents/kstudy-security/backend/` (người điều phối
đang sửa I1, I2, W4, V5 song song ở đó – các tệp `device/DeviceService.kt`, `attendance/CheckInService.kt`,
`security/PasswordChangeRequiredFilter.kt`, `common/NatPolicy.kt`: ĐỪNG sửa 4 tệp này trong bản sao). Ngoại lệ: được sửa
`/home/hnd/Documents/kstudy-security/docs/api-contract.md` trực tiếp (chỉ các đoạn về token/401). Không commit. Không đụng app/.
Không sửa migration V1–V5; schema mới = `V6__*.sql`.

Bối cảnh: chỉ demo LAN. Ưu tiên tốc độ: chạy test có mục tiêu + lân cận, KHÔNG chạy toàn bộ (người điều phối chạy một lần sau khi gộp;
toàn bộ nay chỉ ~3,5 phút nhưng hai bên song song sẽ tranh CPU). Mỗi sửa có test đỏ-trước/xanh-sau, ghi lại tên test.

## Phải sửa
- **V7 (Info → làm)** access token còn dùng được ≤ 15 phút sau khi admin vô hiệu hóa tài khoản, đặt lại mật khẩu, đổi vai trò, hoặc người dùng
  đổi mật khẩu. Thiết kế đề xuất: cột mới `users.token_version BIGINT NOT NULL DEFAULT 0` (V6), KHÔNG dùng `users.version` (nó tăng cả khi
  sửa hồ sơ → đăng xuất oan). Tăng `token_version` ở mọi chỗ: setEnabled(false), resetPassword, đổi vai trò, changePassword thành công
  (đi cùng các UPDATE có sẵn trong `user/UserRepository.kt`, kể cả `changePasswordIfUnchanged`/`adminResetPassword`...). Access token mang claim
  `tv`; kiểm theo request (một converter/validator sau JwtDecoder hoặc filter sau Spring Security): đọc `token_version` + `enabled` của user
  bằng query nhẹ, cache ngắn (Caffeine/ConcurrentHashMap có hạn ≤ 5–10 giây, có trần số khóa) – hoặc không cache nếu đo thấy rẻ. Lệch hoặc
  disabled → 401 `TOKEN_REVOKED` (thân lỗi theo `ErrorBody` hiện có). Token cũ không có claim `tv` → từ chối (chỉ là demo, không cần tương thích).
  Refresh token đã bị thu hồi sẵn ở các luồng này – kiểm lại. Test: admin vô hiệu hóa/đặt lại mật khẩu/đổi vai trò → access token cũ bị 401
  ngay (trong hạn cache test đặt 0); người dùng sửa hồ sơ (PUT /api/me) → token KHÔNG bị thu hồi; đổi mật khẩu → token cũ 401, token mới dùng được.
- **V3 (Low)** request mang token sai/hết hạn tới endpoint đã xác thực chỉ còn trần IP chung (1200/phút): thêm bộ đếm riêng các phản hồi 401 theo
  IP (vd 60/phút, cấu hình được `app.rate-limit.unauthorized-per-minute`, nhân hệ số NAT như nhóm GENERAL hay không – giải thích), vượt thì 429
  cho request kế tiếp từ IP đó tới endpoint cần xác thực. `/actuator/health` trên cổng chính: chỉ còn trên cổng quản trị khi có profile tls;
  khi bootRun (cổng chính = cổng quản trị) đếm vào bucket GENERAL – nói rõ chọn gì. Test cho cả hai.

## Báo cáo cuối (tiếng Việt)
Danh sách TẤT CẢ tệp đã thêm/sửa trong bản sao (đường dẫn tương đối từ backend/), cách sửa, test đỏ-trước/xanh-sau, test đã chạy + kết quả,
thay đổi hành vi cho app Android, có V6 hay không.
