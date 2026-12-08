# Yêu cầu giao cho agent security-auditor – Bước 11b: review CHỐT bước 10 (sửa lần 5: U1–U9, F1)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng "Phát hiện bảo mật chưa xử lý (theo review bước 9b)" = kết luận lần trước). Chỉ đọc, không sửa file, không ghi tệp nào kể cả trong /tmp. Song song với bạn, test-engineer đang chỉnh `backend/src/test` và khối test trong `backend/build.gradle.kts` để tăng tốc test – không ảnh hưởng code chính. Code chính đã chụp checksum `.claude/prompts/main-sums-after-buoc10.txt` (so với `main-sums-after-buoc8.txt` để thấy tệp nào đổi). `backend/nginx/` có thể còn trên đĩa: bỏ qua.

**Bối cảnh người dùng:** máy chủ chỉ chạy demo trên máy cá nhân. Đây là vòng review CHỐT: không còn High/Critical thì commit; Medium/Low mới ghi lại để sửa vòng sau. Vì vậy hãy phân mức đúng thực tế, ưu tiên tìm lỗi nghiêm trọng hoặc hồi quy do bước 10 gây ra, không cần liệt kê lại những gì đã biết là để sau.

**Bước 10 đã làm** (đường dẫn tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`):
- **U1** `config/TomcatBodyHardening.kt` (mới): Valve đầu engine pipeline, sau `next.invoke` nếu `REQUEST_BODY_FULLY_READ` false → `DISABLE_SWALLOW_INPUT` + `Connection: close`; `maxExtensionSize`/`maxTrailerSize` = 256. `common/RequestBodyGuardFilter.kt`: có header `Transfer-Encoding` → 411 LENGTH_REQUIRED; bỏ nhánh chunked và `drainSmallLeftover`; `GuardedServletInputStream` kiểm hạn tổng trước mỗi lần đọc. `application.yml`: connection-timeout 8s.
- **U3** chỉ nhận `multipart/form-data`, multipart khác 415 mọi đường; `GuardedRequest.getParts()` không gọi super; `strict-servlet-compliance: true`.
- **U4** `common/UserRateLimitFilter.kt` (mới, @Order(-50), sau Security, đếm theo AuthUser.id); `common/RateLimitFilter.kt` bucket AUTH/TOKEN/CHECK_IN/GENERAL, refresh/logout 60/phút/IP riêng, trần IP cho endpoint đã xác thực nâng thành lưới đỡ (check-in 300, chung 1200, tải 300), login vẫn 10/phút/IP + theo username; `common/NatPolicy.kt` (mới) `trusted-nat-cidrs` + hệ số nhân (mặc định 10, trần 1000) cho cả trần phút và trần đồng thời; `common/ConcurrencyLimits.kt`, `common/IpAddresses.kt`, `config/AppProperties.kt`.
- **U5** `user/UserRepository.kt` `resetPasswordByAdmin`/`setEnabledByAdmin` (UPDATE native không kiểm version, tăng version, gán `failed_attempts = 0, locked_until = NULL`); `user/UserService.kt` bcrypt trước, TransactionTemplate cho UPDATE + thu hồi token + audit.
- **U6** `backend/docker-compose.yml` bỏ `env_file`, liệt kê biến trong `environment:` với `${VAR:?…}`; `.env.example`, README.
- **F1** `user/UserRepository.kt` 4 truy vấn tách theo (role?, q?); `UserService.search` chọn truy vấn.
- Rẻ: `@JsonInclude(NON_NULL)` cho ErrorBody; U7 `common/TextPatterns.kt`; U8 `leave/LeaveRequestService.kt` (`studentShare`, max(1, tổng/4)), `leave/dto/LeaveDtos.kt` (`beginWrite`/`abandon`), `leave/LeaveControllers.kt` (ReleaseLeaseInterceptor gọi `abandon()`); U2 và U9 chỉ tài liệu.
- Tài liệu: `docs/api-contract.md`, `backend/README.md`.

## Rà soát (ưu tiên từ trên xuống)
1. **U4 có mở lại brute-force/DoS không**: bucket TOKEN 60/phút/IP cho refresh/logout có thành đường đoán refresh token hay né trần login; trần IP nâng lên 300/1200 cho endpoint "đã xác thực" – request CHƯA xác thực (token sai/hết hạn) bị tính vào bucket nào, có thoát trần chặt không; UserRateLimitFilter tràn bảng khóa; NatPolicy phân tích CIDR (IPv4-mapped IPv6, /0, CIDR sai cú pháp → fail-safe?), hệ số nhân bị lạm dụng; check-in vẫn chống replay/brute-force PIN như trước không (PIN 6 số với trần theo người 20/phút và nhiều tài khoản?).
2. **U1/U3**: Valve có chạy cho cổng quản trị 8081 và cho đường `/error`; có trường hợp nào thân hợp lệ bị cắt nhầm (multipart lớn hợp lệ, keep-alive); 411 có chặn cả request không thân mà vẫn gửi `Transfer-Encoding`; có cách lách bằng `Transfer-Encoding: identity`/viết hoa/khoảng trắng; `strict-servlet-compliance: true` có làm đổi hành vi form-urlencoded/parameter parsing nguy hiểm.
3. **U5**: admin UPDATE không kiểm version – có đường nào sinh viên/giảng viên gọi được (kiểm @PreAuthorize ADMIN, AccessGuard); thu hồi token sau reset có nằm trong cùng transaction; audit đủ.
4. **U6**: compose còn biến nhạy cảm nào bị bỏ sót (thiếu biến làm app chạy với mặc định nguy hiểm, ví dụ seed bật, self-register bật, khóa rỗng); `.env.example` không chứa bí mật thật.
5. **F1**: 4 truy vấn mới chỉ JPQL có tham số; không lộ trường nhạy cảm (UserResponse); không trả entity.
6. **U8/U7**: `abandon()` có rò hoặc nhả hai lần chỗ tải; tổng = 1 có hành vi hợp lý.
7. **Hồi quy**: các mục đã ĐÓNG ở 9b (T1–T12 đã đóng) có bị mở lại; luật CLAUDE.md (AccessGuard 404, AuthUser, @PreAuthorize, AES-GCM converter, AuditService, DTO @Valid, không log bí mật/IP thô, không sửa V1–V5, comment tiếng Việt).

## Báo cáo
Mỗi phát hiện: mã mới (V1, V2…), mức (Critical/High/Medium/Low/Info), file:dòng, kịch bản khai thác cụ thể, cách sửa. Bảng trạng thái các mã cũ (U1–U9, F1, R7, R10/M4, L2, L6, R12): ĐÓNG / ĐÓNG MỘT PHẦN / CÒN. Kết luận rõ ràng: có chặn commit không (chặn nếu còn High/Critical).
