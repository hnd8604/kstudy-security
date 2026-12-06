# Yêu cầu giao cho agent backend-dev – Bước 1: sửa lỗi bảo mật module đơn nghỉ

Sửa các lỗi bảo mật mà security review đã tìm ra trong backend Kstudy. Đọc CLAUDE.md trước. Danh sách đầy đủ kèm vị trí nằm ở bảng "Phát hiện bảo mật chưa xử lý" trong `.claude/TIEN-DO.md`; dưới đây là yêu cầu cụ thể. Hiện trạng: 67 test, 64 đạt, 3 `@Disabled` (chạy `cd backend && ./gradlew test`, Docker có sẵn). Code đơn nghỉ: `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/leave/`; test: `backend/src/test/kotlin/vn/edu/actvn/kstudy/api/leave/` (LeaveRequestTest, LeaveAttackTestBase, LeaveRaceConditionTest, LeaveUploadAttackTest, LeaveAbuseTest, LeaveDataExposureTest, LeaveRateLimitTest).

## Phải sửa
**H1 – Giả X-Forwarded-For** (High):
- `backend/nginx/nginx.conf`: ở cấp `server` (áp dụng cho MỌI location, kể cả `location = /actuator/health`), đặt `proxy_set_header X-Forwarded-For $remote_addr;` (ghi đè, không dùng `$proxy_add_x_forwarded_for`), `X-Forwarded-Proto https`, `X-Forwarded-Host $host`, `X-Forwarded-Port` đúng cổng HTTPS, `Host $host`. Lưu ý: nginx không kế thừa `proxy_set_header` của cấp cha nếu location tự khai báo bất kỳ `proxy_set_header` nào; hãy xóa các khai báo trùng trong location. Thay `return 301 https://$host...` bằng server_name/host cố định nếu làm được hợp lý.
- `docker-compose.yml`: network có subnet cố định, IP tĩnh cho nginx; `application.yml`: `server.tomcat.remoteip.internal-proxies` chỉ khớp IP đó (cấu hình được qua biến môi trường, mặc định an toàn: không tin dải RFC1918).
- `AuditService`: chỉ ghi `ip` nếu là IP literal hợp lệ (IPv4/IPv6, không tra DNS), nếu không ghi null. Ghi audit không bao giờ được thất bại vì metadata.
- `RateLimitFilter`: với `/api/auth/login` đếm thêm theo username đã chuẩn hóa (lowercase, trim) bên cạnh IP. Cẩn thận: đọc body ở filter sẽ làm mất body cho controller; nếu khó thì đặt giới hạn theo username trong AuthService (vẫn trả 429 cùng định dạng). Sửa comment sai ở dòng ~57.
- Thêm test: XFF giả không đổi khóa rate limit (MockMvc: đặt remoteAddr là IP không tin cậy + header XFF); XFF dài 100 ký tự không làm mất audit CHECKIN_REJECTED; login vượt giới hạn theo username dù đổi IP.

**M1 – Làm đầy đĩa**: tối đa N đơn PENDING mỗi sinh viên mỗi lớp (mặc định 5) và tổng byte đính kèm mỗi sinh viên trong 30 ngày (mặc định 50 MB), cấu hình trong `app.storage.*`/`app.leave.*`; kiểm tra có khóa (advisory lock theo student_id hoặc SELECT ... FOR UPDATE) để không bị race. Thu hẹp cửa sổ ngày tương lai từ 180 xuống 60 ngày. Đơn gắn session: phiên không được quá 30 ngày trước.

**M2 – DoS khi tải file**: tách đọc/giải mã file ra khỏi transaction (lấy metadata trong transaction ngắn, trả connection rồi mới đọc file); kiểm tra `alreadyPending` + hạn mức TRƯỚC khi `inspect` đọc file; Dockerfile thêm `-XX:MaxRAMPercentage=75`, compose thêm `mem_limit` cho backend. Rate limit riêng cho tải file đính kèm (ví dụ 30/phút) trong RateLimitFilter. (Mã hóa dạng stream là tốt nhưng không bắt buộc; nếu không làm, ghi lại.)

**M3 – Audit khi xem/tải dữ liệu sức khỏe**: thêm `AuditAction.LEAVE_ATTACHMENT_DOWNLOADED` (ghi attachmentId, leaveRequestId, classId, KHÔNG ghi tên file) cho mọi lần tải; `LEAVE_VIEWED` khi người xem chi tiết đơn không phải chủ đơn. Không ghi lý do/ghi chú.

**M4 – Superuser Postgres**: tạo role ứng dụng không phải superuser. Cách gợi ý: script init trong `docker-compose` (mount vào `/docker-entrypoint-initdb.d/`) tạo role `kstudy_app` (LOGIN, mật khẩu từ biến môi trường), Flyway chạy bằng role owner (`spring.flyway.user/password`), migration V3 cấp quyền: SELECT/INSERT/UPDATE/DELETE trên bảng nghiệp vụ, CHỈ SELECT/INSERT trên `audit_logs`, USAGE trên sequence; ALTER DEFAULT PRIVILEGES cho bảng sau này. Testcontainers phải vẫn chạy (nếu test dùng một user duy nhất thì giữ được, miễn cấu hình production tách user). Ghi rõ biến môi trường mới vào `backend/.env.example` (không chứa bí mật thật). Chuyển hash chain sang HMAC là tùy chọn: chỉ làm nếu không phá dữ liệu/test hiện có, nếu không thì ghi lại.

**L1**: `@Transactional(rollbackFor = [Exception::class])` cho `submit` (và các hàm ghi file khác); trong `AttachmentStorage.save` bọc ghi file bằng try/catch, xóa file ghi dở, ném `UncheckedIOException`. Bỏ `@Disabled` của test "loi luu tep tren dia thi khong de lai don nua voi, gui lai duoc" và làm nó xanh.

**L3**: bỏ cột `sha256` (migration mới, không sửa V2) và mọi chỗ dùng; GCM tag đã lo toàn vẹn.

**L5**: thêm `@Version` cho `AttendanceRecord` (migration thêm cột version) HOẶC khóa PESSIMISTIC_WRITE khi đọc bản ghi điểm danh để sửa (cả trong LeaveRequestService lẫn SessionService.adjust); `closeExpired` đóng từng phiên trong transaction riêng.

**Lỗi page quá lớn**: chặn trần `page` (ví dụ 10.000) trong `pageable()` hoặc trả 400; áp dụng cho mọi endpoint phân trang có dùng chung. Bỏ `@Disabled` của test "page qua lon khong duoc gay loi 500" và làm nó xanh.

**Phòng thủ nhiều lớp (đã quyết định: admin KHÔNG duyệt đơn)**: trong `LeaveRequestService.review()` kiểm tra thêm `user.role == Role.TEACHER`, không chỉ dựa vào @PreAuthorize.

**Info nhẹ, làm nếu rẻ**: `.dockerignore` (loại `.env*`, `nginx/certs`, `data/`, `build/`, `.gradle/`); compose thêm `cap_drop: [ALL]`, `security_opt: [no-new-privileges:true]` cho backend; `scripts/gen-secrets.sh` không bật seed mặc định và sinh mật khẩu seed mạnh hơn (≥ 16 ký tự ngẫu nhiên). `DataIntegrityViolation` trong submit: phân biệt theo tên constraint thay vì mọi lỗi đều là LEAVE_ALREADY_PENDING.

## Không làm lần này (ghi lại trong báo cáo)
- L2 (AAD cho AES-GCM) – test "hai tep tren dia bi doi cho..." giữ `@Disabled`.
- L4 (tmpfs cho multipart), L6 (dọn file mồ côi) – chỉ làm nếu rất nhanh.

## Ràng buộc
- Không đụng app/. Không commit. Không sửa V1/V2 đã có: thêm V3, V4...
- Cập nhật `docs/api-contract.md` nếu thay đổi hành vi API (mã lỗi mới cho hạn mức, 400 cho page...).
- Cập nhật cấu hình mẫu trong `application.yml` với giá trị mặc định an toàn.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` và báo kết quả THẬT (tổng / đạt / trượt / skipped). Không được để test đỏ; không được đánh @Disabled thêm test nào để che lỗi.
- Không chạy được `docker compose up` thì nói rõ là chưa chạy thử cấu hình Docker/nginx; nếu có thể, ít nhất chạy `docker compose config` và `nginx -t` (qua container nginx) để kiểm cú pháp.

## Báo cáo
Với MỖI mã lỗi (H1, M1, M2, M3, M4, L1, L3, L5, page, role check, các Info): đã sửa thế nào (file:dòng), test nào chứng minh. Liệt kê cái chưa làm và lý do. File đã tạo/sửa. Kết quả test.
