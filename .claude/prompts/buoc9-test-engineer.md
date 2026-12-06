# Yêu cầu giao cho agent test-engineer – Bước 9: rà test của bước 8 (sửa lần 4: T1–T12)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md` (bảng "Phát hiện bảo mật chưa xử lý" mô tả T1–T12 trước khi sửa). Bước 8 (backend-dev, yêu cầu ở `.claude/prompts/buoc8-sua-lan-4.md`) đã sửa:
- **T1** `common/RequestBodyGuardFilter.kt` (filter trước Security, 413 BODY_TOO_LARGE + `Connection: close`, đếm cả thân chunked), `config/JacksonLimitsConfig.kt` (StreamReadConstraints), `GlobalExceptionHandler` (StreamConstraintsException → 413), `application.yml` (`app.limits.max-body-bytes: 65536`, `max-http-form-post-size`).
- **T2** `common/ConcurrencyLimits.kt` (ConcurrentRequestLimitFilter: 8 request đồng thời/IP → 429 + `Retry-After: 1`), `GuardedServletInputStream` trong RequestBodyGuardFilter (hạn tổng thời gian đọc thân: JSON 10s, multipart 90s → 408), `max-swallow-size: 0` + `drainSmallLeftover`.
- **T3** multipart chỉ nhận ở `POST /api/classes/{id}/leave-requests`, nơi khác 415 MULTIPART_NOT_ALLOWED; filter tự parse multipart (GuardedRequest); `UploadConcurrencyFilter` trần 1 upload/người (PerKeyPermits).
- **T4** `user/User.kt` @DynamicUpdate + @Version, migration `V5__user_version.sql`, `UserRepository.changePasswordIfUnchanged`, `AuthService.changePassword` bcrypt ngoài transaction, 409 UPDATE_CONFLICT.
- **T5** `leave/LeaveRequestService.kt` trần tải theo người + giữ chỗ cho TEACHER/ADMIN. **T6** `common/TextPatterns.kt`. **T9** `LeaveControllers.kt` ReleaseLeaseInterceptor. **T12** `auth/TokenService.revoke` một UPDATE nguyên tử (`RefreshToken.kt` revokeByHashIfActive).
- T7, T8, T10, T11: script/README/Dockerfile/compose (không cần test tự động, chỉ rà nếu rẻ).
- `application-test.yml` nâng trần theo IP/người lên 100 cho test mặc định; các test chuyên biệt tự đặt lại giá trị thật.

Hiện trạng: `cd backend && ./gradlew cleanTest test` → 282 test, 281 đạt, 0 trượt, 1 skipped (L2, cố ý). Thư mục `backend/nginx/` có thể còn trên đĩa nhưng không dùng – bỏ qua.

**Song song với bạn, agent security-auditor đang đọc code chính trong `backend/`. TUYỆT ĐỐI KHÔNG sửa (kể cả tạm thời) file nào ngoài `backend/src/test`.** Mutation làm trên bản sao: `rsync -a --exclude build --exclude .gradle --exclude nginx /home/hnd/Documents/kstudy-security/backend/ /tmp/claude-1000/s/287825329582/scratchpad/mut/`, gỡ phần sửa và chạy gradle TRONG bản sao. Test mới/sửa viết vào cây thật (`backend/src/test`) và đồng bộ sang bản sao khi cần. Code chính đã chụp checksum (`.claude/prompts/main-sums-after-buoc8.txt`) và sẽ bị so lại sau khi bạn xong.

## Việc 1: mutation trên bản sao
backend-dev đã thấy 6 file test có sẵn đỏ-trước-xanh-sau (T1, T2, T3, T4, T6 + SlowRequestBodyTest) và đột biến cho T5, T9. CHƯA kiểm chứng, làm cho từng mục, báo đỏ/xanh; mục nào không đỏ thì làm chặt test trong cây thật:
- **T12**: đưa `revoke` về đọc-rồi-ghi (findBy… → set revoked → save) → `RevokeAtomicTest` có đỏ không. Tương tự `PerKeyPermitsTest`: bỏ trả permit / bỏ trần theo khóa.
- **T1**: bỏ `JacksonLimitsConfig` (chỉ còn filter) → có test bắt chuỗi JSON 20 000 ký tự trong body < 64 KB không; nâng `max-body-bytes` lên vô hạn → test 1 MB có đỏ; bỏ nhánh đếm chunked (chỉ kiểm Content-Length) → test chunked có đỏ; bỏ `Connection: close`.
- **T2**: bỏ hạn tổng thời gian đọc thân (giữ timeout Tomcat) → test thân chậm có đỏ; đổi trần IP 8 → vô hạn; bỏ release permit trong finally (cả đường lỗi và đường async) → có test thấy chỗ bị rò; `max-swallow-size` trở lại mặc định.
- **T3**: cho multipart qua ở mọi đường → test 415 đỏ; bỏ trần 1 upload/người.
- **T4**: bỏ @Version (giữ @DynamicUpdate) và ngược lại; đưa bcrypt vào lại transaction → `ChangePasswordPoolTest` có đỏ; bỏ điều kiện `enabled = TRUE` trong `changePasswordIfUnchanged`.
- **T6**: bỏ từng dải mới thêm (Hangul filler, braille trống, tag U+E0000–E007F, U+200E/200F/061C, variation selectors, "chỉ toàn ký tự vô hình") → test tương ứng đỏ.

## Việc 2: lỗ hổng chưa có test
1. **Thứ tự filter**: ConcurrentRequestLimitFilter (HIGHEST+20) → RequestBodyGuardFilter (HIGHEST+30) → RateLimitFilter → Spring Security. Test khẳng định: request chưa đăng nhập vượt kích thước nhận 413 (không phải 401), request bị 429 theo IP không đọc thân, 413/415/408 không đi qua đăng nhập và không ghi audit thừa.
2. **Cổng quản trị**: trần theo IP và giới hạn thân không chặn healthcheck 8081 (có test hay chưa; chưa thì thêm).
3. **Mã lỗi nhất quán**: 413/415/408/409/429 mới trả đúng body lỗi JSON theo `docs/api-contract.md` (mã lỗi, thông báo tiếng Việt), không lộ stacktrace/tên lớp.
4. **Tải tệp hợp lệ không bị chặn nhầm**: tệp đúng giới hạn tối đa (biên ± 1 byte), multipart có nhiều trường văn bản, tên tệp Unicode; JSON đúng 64 KB (biên). Request hợp lệ thứ 8 từ cùng IP vẫn qua, thứ 9 bị 429, xong thì trở lại 200.
5. **T4 phía admin**: admin vô hiệu hóa/đặt lại mật khẩu xen giữa updateProfile và changePassword của sinh viên (tất định bằng latch) → thao tác admin không bị đảo ngược; admin sửa hai lần liên tiếp không bị 409 giả.
6. Chạy các lớp phụ thuộc thời gian/đồng thời (ConcurrentRequestLimit, SlowRequestBody, SlowBodyThreadStarvation, RejectedRequestSwallow, UploadHoldByAnonymous, UploadPerUserLimit, RequestBodyLimit*, LeaveDownloadPerUserLimit, LeaveDownloadRejectedExecutor, AccountUpdateRace, ChangePasswordPool, RevokeAtomic, PerKeyPermits, *Race*, tls/*) **3 lần liên tiếp**; lớp nào lúc xanh lúc đỏ thì làm cho tất định (latch, không sleep đoán mò). Ghi tổng thời gian chạy các lớp chậm.

## Ràng buộc
- Chỉ sửa/thêm file trong `backend/src/test` (cây thật). Phát hiện lỗi thật trong code chính: test `@Disabled("PHÁT HIỆN: ...")` + báo cáo (mức độ, vị trí, cách tái hiện).
- Không đụng app/. Không commit. Tên test/comment tiếng Việt.
- Cuối cùng chạy `cd backend && ./gradlew cleanTest test` TRONG CÂY THẬT, báo kết quả THẬT (tổng/đạt/trượt/skipped, đếm từ `build/test-results/test/*.xml`). Xóa bản sao `mut/` khi xong.

## Báo cáo
Việc 1: bảng mutation → đỏ/xanh → test đã làm chặt. Việc 2: từng mục → test (file + tên) hoặc lý do không làm. Phát hiện mới. File đã tạo/sửa. Kết quả test.
