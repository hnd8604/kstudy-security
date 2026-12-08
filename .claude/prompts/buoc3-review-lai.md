# Yêu cầu giao cho agent security-auditor – Bước 3: review lại sau khi sửa lỗi

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (mục "Đã xong" bước 1–2 và bảng "Phát hiện bảo mật chưa xử lý"). `docs/security-matrix.md` CHƯA tồn tại: dùng các "Luật bảo mật" trong CLAUDE.md làm chuẩn. Chỉ đọc, không sửa file. Toàn bộ `backend/` chưa commit nên không có git diff: hãy đọc trực tiếp các file được nêu.

Hiện trạng: `cd backend && ./gradlew cleanTest test` → 127 test, 123 đạt, 0 trượt, 4 skipped (L2 + 3 test `@Disabled("PHÁT HIỆN: ...")`). Bạn được chạy test và lệnh đọc (grep, docker compose config...), không được sửa file hay commit.

## Trọng tâm review (các chỗ vừa sửa ở bước 1)
1. **H1 / proxy tin cậy**: `backend/nginx/nginx.conf`, `backend/nginx/templates/default.conf.template`, `backend/docker-compose.yml` (subnet, IP tĩnh nginx, `APP_TRUSTED_PROXIES`), `server.tomcat.remoteip.*` trong `application.yml`. Còn đường nào để client giả IP không (header khác như `Forwarded`, `X-Real-IP`, `X-Forwarded-Port/Proto/Host`; truy cập thẳng cổng api không qua nginx; container khác trong cùng mạng; IPv6)? Redirect HTTP→HTTPS có còn dùng Host do client gửi? `common/IpAddresses.kt` có phân tích sai IPv6/IPv4-mapped/zone id, hoặc chậm với chuỗi dài?
2. **Rate limit**: `common/RateLimitFilter.kt`, `auth/LoginRateLimiter.kt`, `FixedWindowRateLimiter`. Đánh giá lại 3 phát hiện Low của bước 2 (IPv6 /64, trần số khóa, NUL trong username) – đồng ý mức độ không, gợi ý sửa cụ thể. Có cách dùng rate limit theo username để khóa người khác (DoS) không, so với khóa tài khoản 5 lần/15 phút hiện có?
3. **M1 hạn mức + race**: `leave/LeaveRequestService.kt` (`lockStudent` advisory lock, kiểm số đơn PENDING, tổng byte 30 ngày). Advisory lock dùng xact hay session lock? Có bị rò khóa với connection pool không? Khóa có bao trọn đoạn kiểm tra → ghi file → insert không? Thứ tự lấy khóa có thể deadlock với khóa dòng điểm danh (L5) không?
4. **M2**: `download` dùng `TransactionTemplate` ngắn rồi mới đọc tệp; còn đường nào giữ connection trong lúc I/O? Giới hạn kích thước, `mem_limit 768m` + `MaxRAMPercentage=75` + 30 lượt tải/phút/IP có đủ để không OOM với tệp tối đa?
5. **M3 audit**: `LEAVE_VIEWED`, `LEAVE_ATTACHMENT_DOWNLOADED` – có lộ dữ liệu nhạy cảm vào metadata/log không; `get()` bỏ `readOnly` có tác dụng phụ không.
6. **M4 role Postgres**: `V3__app_role_grants.sql`, `docker/db-init/01-app-role.sh`, cấu hình datasource/flyway trong `application.yml`, `.env.example`, `scripts/gen-secrets.sh`. Kiểm: role app có CREATE trên schema public không (nếu có, có thể tạo function/trigger/bảng giả)? Có quyền trên `flyway_schema_history` không? `ALTER DEFAULT PRIVILEGES` có đặt đúng `FOR ROLE` owner? Script init có lỗi tiêm lệnh shell/SQL qua biến môi trường mật khẩu không (mật khẩu chứa `'` hoặc `$`)? Mật khẩu owner nằm trong container api: rủi ro thực tế và gợi ý.
7. **L1, L3, L5**: `AttachmentStorage.save` (dọn file dở, UncheckedIOException), V4 bỏ sha256, `findForUpdate` PESSIMISTIC_WRITE trong `LeaveRequestService` và `SessionService.adjust`, `closeExpired` từng phiên một transaction, `close()` dùng `entityManager.refresh(PESSIMISTIC_WRITE)`.
8. **Phân trang** (`common/Paging.kt`), **role check** trong `review()`, **DataIntegrityViolation** theo tên constraint.
9. **Hạ tầng**: `Dockerfile` (user không phải root? base image, ghim phiên bản), `.dockerignore`, compose (`read_only`, `tmpfs`, `cap_drop`, `no-new-privileges`, cổng db/api có bị publish ra host không, healthcheck), nginx TLS (giao thức, cipher, HSTS, giới hạn body khớp giới hạn upload, timeout).
10. **Luật CLAUDE.md** trên các file đã sửa/thêm: @PreAuthorize đủ, AccessGuard trả 404, id người dùng từ AuthUser, không nối chuỗi SQL (kể cả trong V3 và native query mới như `sumBytesUploadedSince`), không log token/mật khẩu/tọa độ, DTO @Valid + giới hạn độ dài, không trả entity.

Cũng xem nhanh test mới có kiểm điều sai không (test xanh nhưng chứng minh sai điều).

## Báo cáo
- Bảng phát hiện: Mức (Critical/High/Medium/Low/Info) | Mã (đặt mã mới R1, R2...) | Mô tả | Vị trí file:dòng | Cách khai thác ngắn | Hướng sửa cụ thể.
- Với từng mã cũ (H1, M1–M4, L1, L3, L4, L5, page, role check, 3 phát hiện của bước 2): ĐÃ ĐÓNG / ĐÓNG MỘT PHẦN / CHƯA ĐÓNG, kèm lý do.
- Kết luận: có chặn commit không (có phát hiện High/Critical chưa sửa không).
