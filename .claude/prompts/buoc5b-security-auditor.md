# Yêu cầu giao cho agent security-auditor – Bước 5b: review đợt sửa lần 2

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng R1–R14 do chính security-auditor tìm ở bước 3). Chỉ đọc, không sửa file. `backend/` chưa commit nên không có git diff: đọc trực tiếp các file nêu dưới. `docs/security-matrix.md` chưa tồn tại: dùng "Luật bảo mật" trong CLAUDE.md làm chuẩn.

**Song song với bạn, agent test-engineer đang thêm/sửa file trong `backend/src/test` (code chính thì KHÔNG đổi).** Nếu chạy gradle mà gặp lỗi biên dịch ở file test đang viết dở, chạy lại sau hoặc chỉ chạy lớp test cụ thể; đừng kết luận từ lỗi đó.

Hiện trạng: 159 test, 158 đạt, 1 skipped (L2). Pool 1 connection: AttendanceSecurityTest 13/13 đạt.

## Báo cáo của backend-dev (tóm tắt, cần kiểm chứng – đây là lời agent, không phải sự thật đã xác nhận)
Đường dẫn gốc `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.
- R1: `attendance/CheckInService.kt` – `checkIn` không còn @Transactional; `processCheckIn` trong TransactionTemplate; bắt ApiException rồi `recordRejection` gọi `audit.log` sau khi trả connection. Đã xóa `AuditService.logIndependently`/REQUIRES_NEW.
- R2: `common/RateLimitFilter.kt` – path có `%` → 400 INVALID_PATH; `normalize` (bỏ `;...`, gộp `//`, xử lý `.`/`..`) trước khi phân loại.
- R3: Semaphore `app.storage.max-concurrent-downloads` (4) trong `leave/LeaveRequestService.download`, tryAcquire → 429, nhả trong finally; `AttachmentStorage.load` + `crypto/CryptoService.decryptToBytes` bớt bản sao; nginx `limit_conn` (tải 4/IP, upload 2/IP); `-XX:+ExitOnOutOfMemoryError`; restart + healthcheck.
- R4: `auth/AuthService.kt:61-67`, `user/UserRepository.kt:28,39` – UPDATE nguyên tử RETURNING (native query có tham số); khóa bằng UPDATE nguyên tử thứ hai.
- R5: `listForClass` @Transactional, audit `LEAVE_LISTED` (classId, page, size, status, leaveRequestIds).
- IPv6 /64 + IPv4-mapped: `common/IpAddresses.rateLimitKey`. Trần số khóa: `FixedWindowRateLimiter(maxKeys=50.000)`, đầy thì khóa mới bị 429, dọn bằng CAS mỗi cửa sổ.
- NUL/ký tự điều khiển: `common/TextPatterns.kt` (chặn Cc và Cf) trên nhiều DTO; SQLState 22021 → 400. Username có ký tự điều khiển → 400, KHÔNG audit LOGIN_FAILED (quyết định của agent).
- R6: nginx read_only + tmpfs, cap_drop ALL + cap_add NET_BIND_SERVICE, CHOWN, SETUID, SETGID, **DAC_READ_SEARCH** (để đọc server.key quyền 600), no-new-privileges; `proxy_max_temp_file_size 0`, `client_body_buffer_size 17m`.
- R7: `pg_try_advisory_xact_lock`, bận → 409 LEAVE_SUBMIT_IN_PROGRESS. R8: `SessionService.open()` refresh PESSIMISTIC_WRITE. R9: `listen [::]`, `ip_range`.
- R11: @PreAuthorize bổ sung + `security/PreAuthorizeCoverageTest`. R13: limit_req :80, gen-secrets không in mật khẩu, `distributionSha256Sum`. R14: chỉ log tên constraint + SQLState.

## Trọng tâm
1. Kiểm chứng từng mục trên có đúng và đủ không; đặc biệt: còn chỗ nào giữ 2 connection cùng lúc (audit trong transaction khác, `@Async`, listener `@TransactionalEventListener`, filter ghi audit...)? `recordRejection` lỗi thì có nuốt mất lỗi nghiệp vụ hay lộ lỗi nội bộ không?
2. R2: `normalize` có lệch với cách Spring/Tomcat chuẩn hóa không (có đường nào Spring vẫn khớp endpoint giới hạn mà filter phân loại sai: `..;`, `\`, chữ hoa, dấu `/` cuối, đuôi `.json`, path parameter giữa đoạn)? Lọc `%` có chặn nhầm request hợp lệ của app không?
3. R4: UPDATE nguyên tử có đúng ngưỡng, đặt lại bộ đếm khi đăng nhập đúng có race với lượt sai không? Native query có tham số thật không?
4. Trần số khóa: đánh giá DoS mới – kẻ tấn công nhiều IP lấp đầy trần → mọi người dùng mới bị 429 tới hết phút. Có nên ưu tiên giữ khóa đăng nhập theo username/route quan trọng? Đề xuất cụ thể nếu thấy cần.
5. NUL/Cf: quyết định không audit username có ký tự điều khiển có chấp nhận được không? Chặn Cf có làm hỏng emoji ghép (ZWJ), tên tiếng Việt, dữ liệu hợp lệ không?
6. R6: `DAC_READ_SEARCH` cho phép đọc mọi file bất kể quyền – rủi ro so với cách khác (chown key cho uid nginx, đọc key trước khi hạ quyền...). nginx chạy master root có cần không?
7. R3: semaphore đặt đúng chỗ (sau kiểm quyền, trước đọc tệp)? Nhả chắc chắn? Tổng RAM đỉnh với 4 lượt đồng thời × tệp tối đa so với heap?
8. Luật CLAUDE.md trên mọi file đã sửa ở bước 4.
9. Trạng thái các mã cũ chưa xong: M2, M3, M4, L4 giờ đã đóng chưa.

## Báo cáo
- Với từng mã R1–R9, R11, R13, R14, 3 Low bước 2, M2/M3/M4/L4: ĐÃ ĐÓNG / ĐÓNG MỘT PHẦN / CHƯA ĐÓNG + lý do.
- Bảng phát hiện mới (mã S1, S2...): Mức | Mã | Mô tả | file:dòng | Khai thác | Hướng sửa.
- Kết luận: còn High/Critical chặn commit không.
