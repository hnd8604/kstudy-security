# Tiến độ dự án Kstudy
_Cập nhật: 07/12/2026 (bước 16 xong)_

## Đang làm
**Bước 16 – ĐÃ COMMIT** `26e8f9f` backend, `7e7c336` app, `fca1e58` docs (không push). Hạn mật khẩu tạm 72h (V9, TEMP_PASSWORD_EXPIRED chỉ khi mật khẩu đúng, REFRESH_DENIED), màn admin duyệt/thu hồi thiết bị, mã SV chữ hoa + unique upper() (bản trùng lưu `student_code_conflicts`), GET /api/attendance/overview (GV/admin ≤10 lớp/trang, 30/phút, projection không giải mã), bí danh SV trong context AI, đính kèm/xem minh chứng đơn nghỉ, SecureScreen đếm tham chiếu.
- Review: security-auditor (không chặn; M1 bí danh, M2 overview DoS, L1–L6) + /code-review (test AiPromptBuilder bị rỗng, race chọn tệp, …) — đã sửa hết.
- Kiểm chứng: backend **134 lớp, 611 test, 0 trượt, 1 skipped**; app **483/483**, assembleDebug + assembleRelease OK.
- Còn mở: biệt danh/gõ sai tên vẫn có thể lọt sang Gemini (giới hạn ghi trong matrix); người >300 lớp chạm hạn mức overview; chưa đặt thinkingConfig Gemini; chưa chạy app thật/instrumented trên thiết bị; mật khẩu tạm vẫn dùng được trong 72h bởi ai có nó.

**Bước 15 – ĐÃ COMMIT** `f5b80cd` backend, `563bc0c` app, `efb7746` docs (không push). Người dùng: "chuyển các màn còn lại sang backend". Hợp đồng: mục "Bước 15" cuối `docs/api-contract.md`. Quyết định mặc định: xóa người dùng = khóa tài khoản; mật khẩu tạm do server sinh; thông báo do server tạo; AI qua proxy (khóa trong backend/.env).
- Review: security-auditor (không chặn; M1 file Excel mật khẩu tạm, L1 DoS bcrypt import, L2–L4 đã sửa) + /code-review (markAllRead, N+1 AI, maxOutputTokens/thinking, mapper riêng cho phản hồi Gemini, Retry-After tải tệp, audit khi không đổi, tách module stats) — đã sửa hết. Phiên chính sửa thêm: context AI ≤16000 + thân ≤60KB, import chia lô theo byte + thử lại 429/IMPORT_BUSY.
- Kiểm chứng: backend `cleanTest test` **127 lớp, 562 test, 0 trượt, 1 skipped**; app **401/401**, assembleDebug + assembleRelease OK, không còn Firebase/jbcrypt, không cần google-services.json.
- Còn mở (ghi trong security-matrix mục 4): mật khẩu tạm chưa có hạn dùng (cần V9 `temp_password_expires_at`), họ tên/mã SV gửi sang Gemini (chưa bí danh), giả lượt `history` để dùng proxy đa dụng trong hạn mức, mã SV phân biệt hoa/thường (L7), chưa có màn chọn tệp minh chứng đơn nghỉ, thống kê admin gọi từng lớp (N+1), chưa đặt thinkingConfig cho Gemini, test instrumented chưa chạy trên thiết bị.

Bước 14 – ĐÃ COMMIT `d4be1cb` backend, `b2bbf58` app, `d3c3cd4` docs (không push) (người dùng chọn "luồng bảo mật": lớp bảo mật Android + chuyển đăng nhập/phiên/quét mã sang backend, các màn khác tạm giữ Firestore).
- Tài liệu: `docs/security-matrix.md` (MỚI: 10 chức năng + 11 cơ chế, vị trí code, test, cấu hình, giới hạn); `docs/api-contract.md` thêm `developerOptions` và `DEVICE_KEY_IN_USE`.
- Backend: cờ `developerOptions` + `app.security.reject-developer-options` (mặc định false, env `APP_REJECT_DEVELOPER_OPTIONS`, compose + .env.example); một khóa thiết bị một tài khoản (`DeviceService` không còn @Transactional, TransactionTemplate + audit `DEVICE_KEY_REJECTED` sau rollback; `V7__device_key_unique.sql` thu hồi bản trùng cũ + chỉ mục `uq_devices_key_in_use`). Test: `IntegrityPolicyTest` 4, `AttendanceSecurityTest` 27 (4 mới), CheckInPool/SessionCloseRace/AppRole*/PreAuthorize xanh. CHƯA chạy toàn bộ bộ test.
- App: `data/remote/` (ApiConfig, ApiError, SecureHttp: CA riêng + CertificatePinner + TLS1.2/1.3, ApiClient: Mutex refresh/logout, Api, ApiModels), `security/` (SecureTokenStore AES-GCM Keystore, DeviceKeyManager EC P-256, IntegrityRules/DeviceIntegrity, SecureScreen FLAG_SECURE), repository ApiAuth/CheckIn/SecureSession, `ui/teacher/TeacherSessionStartFragment.kt` mới, viết lại `TeacherQrCodeFragment`, sửa StudentScan/Profile/Login/AuthViewModel/StudentViewModel/TeacherClassDetail; bỏ đăng nhập Firestore (nhánh mật khẩu văn bản thuần); R8 bật cho release; network_security_config; loại token khỏi backup; `<queries>` gói root. Unit test app 401/401 (23 mới); assembleDebug + assembleRelease OK.
- Máy dev: đã cài Android SDK vào `~/Android/Sdk` (platform 36.1, build-tools 36.0.0), `local.properties` (không commit). Repo không có `google-services.json`; đã dùng tệp giả để build rồi XÓA.
- Review: security-auditor (Z1–Z10, không chặn commit) + /code-review; đã sửa hết: FLAG_SECURE theo vòng đời view + màn admin, "thế hệ phiên" (epoch) trong ApiClient (request phiên cũ không dùng token phiên mới), đổi mật khẩu trong authMutex, đăng nhập lại thu hồi refresh token cũ, logout xóa token đồng bộ rồi thu hồi nền, DeviceService trả thiết bị khi cùng tài khoản vấp chỉ mục, khóa canonical (bỏ "=" vẫn 409), NSC chỉ tin CA hệ thống. /security-review (skill lỗi vì không có origin/HEAD, rà tay diff so với HEAD): không phát hiện.
- Kiểm chứng trước commit: backend `cleanTest test` **115 lớp, 476 test, 0 trượt, 1 skipped**; app unit test **405/405**, assembleDebug + assembleRelease OK.

## Đã xong (đã kiểm chứng)
- **06/12/2026 khuya – Bước 13 COMMIT** `4ed594c` fix(backend): V7 (claim `tv` + `users.token_version` V6 + trigger đổi role, TokenRevocationFilter/Service cache 5s, 401 TOKEN_REVOKED; token mới bỏ qua bản đệm cũ – M1), V3 (bộ đếm 401/IP, miễn Bearer chữ ký hợp lệ – M2; health chỉ ở cổng quản trị khi tls), I1+L3 (thiết bị FOR UPDATE khi duyệt/thu hồi), I2 (check-in trùng đồng thời → ALREADY_CHECKED_IN + audit), W4 (mật khẩu tạm chỉ GET /api/me), V5+L1 (dải NAT quá rộng/bao trọn IPv4 bị từ chối), L2 (purge cache). Tài liệu W3, V4. Test đủ: **113 lớp, 465 test, 0 trượt, 1 skipped, 5m11s**. security-auditor rà b13: không chặn; mọi phát hiện đã sửa. `5c011dc` prompt bước 13; `b0bd3bf` sửa comment.
- **06/12/2026 tối – COMMIT (không push)** trên `chore/claude-agent-setup`: `4a8975b` feat(backend) lõi + test, `e850457` feat(leave), `5d1d92e` build(backend) Docker/TLS, `1c2449d` docs, `d112284` chore(claude). Commit 1 và 2 đã biên dịch thử đúng nội dung index (`git checkout-index` → `compileKotlin compileTestKotlin` OK). Trước commit: `./gradlew cleanTest test` **109 lớp, 438 test, 0 trượt, 0 lỗi, 1 skipped (L2), 3m22s** (mốc cũ 10m45s); 437 `@Test` trong nguồn đều có trong kết quả. /code-review, /security-review và security-auditor rà b12: không High/Critical.
- Đã commit trên nhánh `chore/claude-agent-setup` (3 commit): 22 skill, CLAUDE.md, 4 agent (backend-dev, android-dev, test-engineer, security-auditor), `docs/huong-dan-agent-skill.md`.
- Chưa commit nhưng xong: lệnh `/tam-dung`, `/hoan-thanh` (`.claude/skills/`), các yêu cầu giao agent trong `.claude/prompts/` (buoc1 … buoc10, buoc10c, buoc11b; checksum `main-sums-after-buoc10.txt` là mốc code chính hiện tại).
- Backend có sẵn: auth/JWT/khóa tài khoản, user, classroom, attendance (QR động HMAC, PIN, geofence, chống mock, chống replay), device binding, audit hash chain, rate limit, AES-GCM. Module đơn nghỉ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/leave/`. Migration V1–V5 (V5 = `V5__user_version.sql`, khóa lạc quan users). Không có V6.
- Bước 1–7 (04–05/12): sửa H1, M1–M4, L1–L5, R1–R14, S1–S10; bỏ nginx, Spring Boot tự chạy HTTPS (profile `tls`, `application-tls.yml`, HSTS, `TlsFailFastListener`, cổng quản trị 8081 nghe 127.0.0.1). Chi tiết trong các file `.claude/prompts/buoc1…buoc7b`.
- Bước 8 (backend-dev, `buoc8-sua-lan-4.md`): T1 (`common/RequestBodyGuardFilter.kt` 413 + `config/JacksonLimitsConfig.kt`), T2 (`common/ConcurrencyLimits.kt` 8 request/IP → 429; hạn đọc thân 10s/90s → 408; `max-swallow-size: 0`), T3 (multipart chỉ ở POST leave-requests; 1 upload/người), T4 (@DynamicUpdate + @Version, V5, 409 UPDATE_CONFLICT), T5–T12.
- Bước 9 (test-engineer, `buoc9-test-engineer.md`): mutation T1–T6, T9, T12 đều ĐỎ; 14 file test mới; phát hiện F1. Bước 9b (security-auditor): U1–U9.
- Bước 10 (backend-dev, `buoc10-sua-lan-5.md`): U1 (`config/TomcatBodyHardening.kt` Valve tắt đọc bỏ thân + `Connection: close`; `Transfer-Encoding` → 411; connection-timeout 8s), U3 (chỉ `multipart/form-data`, khác → 415), U4 (`common/UserRateLimitFilter.kt` đếm theo user sau Security; bucket TOKEN 60/phút/IP cho refresh/logout; `common/NatPolicy.kt` trusted-nat-cidrs), U5 (UPDATE admin không kiểm version, bcrypt trước transaction), U6 (compose bỏ `env_file`, `${VAR:?}`), F1 (`GET /api/admin/users` không q → hết 500; 4 truy vấn tách), `ErrorBody` NON_NULL, U7, U8, U2/U9 tài liệu. Đỏ-trước cho U1 (nửa chunked), U3, U4, U5, F1. Compose thật OK (411, 415, upload/tải, thiếu biến → dừng với thông báo tiếng Việt, RestartCount=0). Đổi hành vi cho app: phải gửi Content-Length; admin không còn 409; rate limit theo user.
- Tự kiểm sau bước 10: XML kết quả mới hơn mọi file nguồn → 105 lớp, **410 test, 409 đạt, 0 trượt, 1 skipped** (L2); không `.env`/certs trong repo; `app/` không đổi.
- Bước 11b (security-auditor, `buoc11b-security-auditor.md`, review CHỐT): **KHÔNG CHẶN COMMIT**. ĐÓNG U1, U3, U5, U6, U7, U8, F1; U4 đóng một phần (→ V1, V2). Phát hiện V1–V7 (bảng dưới). V1 tôi đã tự xác nhận bằng cách đọc `application.yml:116-123`.

- **V1 (06/12/2026, phiên tiếp tục, tôi tự làm song song với 10c)**: bỏ `check-in-per-minute`/`general-per-minute`/`download-per-minute` khỏi `application.yml` (mặc định 300/1200/300 có hiệu lực), thêm `trusted-nat-cidrs: ${APP_RATE_LIMIT_TRUSTED_NAT_CIDRS:}` (khai rõ, không dựa relaxed binding); compose + `.env.example` truyền `APP_RATE_LIMIT_TRUSTED_NAT_CIDRS`; `docs/api-contract.md:15`, `backend/README.md:84` ghi tên biến. Test mới `src/test/kotlin/.../config/RateLimitYamlTest.kt` (3 test, Binder nạp application.yml thật): ĐỎ với yml cũ (2/3 trượt), XANH với yml mới (3/3) – chạy trên bản sao ở scratchpad. Checksum mới `.claude/prompts/main-sums-after-v1.txt` (82 tệp; lệch so với buoc10 đúng 5 tệp: build.gradle.kts, docker-compose.yml, .dockerignore, .env.example, application.yml). Tổng test mong đợi: 413.

## Đang dở
- **Bước 12 – backend-dev sửa lần 6 XONG (trên bản sao) và ĐÃ CHÉP VỀ `backend/`** (18 tệp, danh sách `scratchpad/b12-changed-clean.txt`): W1, X6, X2 (+ đang khóa thì đổi mật khẩu 403 ACCOUNT_LOCKED), X3, X1 (check-in FOR SHARE phiên; adjust/review FOR UPDATE phiên), W2, X5, V2. Không V6. Đỏ-trước 42 test/20 trượt → xanh; lân cận 206 test xanh (trên bản sao). Đổi hành vi app: máy đăng ký lại sau thu hồi = PENDING; 409 DEVICE_ALREADY_REVOKED; 403 ACCOUNT_LOCKED khi đổi mật khẩu; OUT_OF_RANGE không còn số mét; AUTH/TOKEN không nhân hệ số NAT. **security-auditor rà bước 12 ĐANG CHẠY NỀN.**
- **Bước 10c – tăng tốc bộ test – DỪNG LẠI (06/12 20:4x, tôi quyết):** lượt chạy lại không sửa thêm gì, lượt đo chạy 26+ phút (tranh tài nguyên với test song song trên bản sao) rồi đứng ở LeaveRaceConditionTest. GIỮ các sửa 10c đã có (dưới); lượt test đủ cuối cùng kiểm chúng. Gắn @Tag("slow")/maxParallelForks: để sau. **LỖI CỦA 10c ĐÃ SỬA (06/12 21:xx):** `SharedPostgres` trả container làm `@Bean @ServiceConnection` → khi một context bị đóng (cache đầy) `TestcontainersLifecycleBeanPostProcessor` gọi close() → container dùng chung chết (HikariPool total=0, test treo/trượt hàng loạt ở LeaveAbuseTest). Sửa `TestcontainersConfiguration.kt`: không còn bean container, chỉ bean `JdbcConnectionDetails` + `FlywayConnectionDetails`; `AppRoleRuntimeTest` dùng `SharedPostgres.container` trực tiếp. Lưu ý: `.withReuse(true)` KHÔNG có tác dụng vì `~/.testcontainers.properties` không bật `testcontainers.reuse.enable`. Lần trước bị dừng giữa chừng lúc 16:10. Đã đo mốc: `./gradlew cleanTest test` mất **10m45s**. Đã sửa (chưa kiểm test xanh): `backend/build.gradle.kts` (khối test: `outputs.upToDateWhen { false }`, `testLogging` in nguyên nhân, task mới `fastTest` loại `@Tag("slow")`), `src/test/resources/application-test.yml`, `src/test/kotlin/vn/edu/actvn/kstudy/api/{IntegrationTest.kt, TestcontainersConfiguration.kt (.withReuse(true)), auth/LoginLockLifecycleTest.kt, auth/LoginLockConcurrencyTest.kt, tls/TlsTestBase.kt, db/AppRoleRuntimeTest.kt, common/ClientIpSpoofingTest.kt}`. Chưa gắn `@Tag("slow")` cho lớp nào, chưa thử maxParallelForks, không có `gradle.properties`. `./gradlew compileTestKotlin` BIÊN DỊCH ĐƯỢC (16:11). CHƯA chạy test sau các sửa này → chưa biết còn xanh. Code chính (`src/main`) KHÔNG đổi; `build.gradle.kts` lệch checksum `main-sums-after-buoc10.txt` là do 10c (được phép, chỉ khối test).

## Bước tiếp theo
(Quy tắc: hết High/Critical là commit; ưu tiên tốc độ, làm song song; test đủ một lần trước commit ~5 phút.)
1. Còn tồn đọng nhỏ (Info/chấp nhận cho demo): đua refresh với admin đặt lại mật khẩu (cửa sổ vài ms; sửa: đọc user FOR SHARE trong refresh hoặc lưu token_version vào refresh_tokens), health ping DB khi bootRun (`management.endpoint.health.cache.time-to-live`), V6 (keep-alive), U2, R7, R10/M4, L2 (AES-GCM AAD), L6, R12, N3 (ngân sách chung cho dải NAT).
2. Tăng tốc test (tùy chọn): `@Tag("slow")` + `fastTest`, maxParallelForks.
3. Lộ trình: thống kê, xuất Excel, thông báo (WorkManager polling), tự phục hồi mật khẩu, proxy Gemini → chuyển app Android sang backend (gỡ Firebase, Retrofit, Keystore, SSL pinning, gửi Content-Length, 429 `Retry-After` + jitter, Mutex tuần tự hóa refresh VÀ logout, KHÔNG gửi Authorization tới login/refresh/logout/register; xử lý mã mới: 401 TOKEN_REVOKED, device PENDING sau thu hồi, 403 ACCOUNT_LOCKED khi đổi mật khẩu, 409 DEVICE_ALREADY_REVOKED, 403 PASSWORD_CHANGE_REQUIRED cho PUT /api/me; root/emulator, FLAG_SECURE, R8) → viết `docs/security-matrix.md`.
4. Khi người dùng muốn: push nhánh / mở PR vào main.

## Chờ người dùng quyết định
- (Đã trả lời 06/12/2026, phiên tiếp tục) BỎ bước 11 của test-engineer (mutation U1, U3, U4, U5, F1); lỗ hổng V1 lấp bằng test của bước sửa V1.
- (Đã trả lời 06/12/2026, phiên tiếp tục) Cho Claude xóa `backend/nginx/` → ĐÃ XÓA (chỉ có nginx.conf, templates/default.conf.template, certs/.gitkeep) và bỏ dòng `nginx` trong `backend/.dockerignore`.
- (Đã trả lời 06/12/2026) Sau 11b: SỬA V1 rồi commit; V2–V7 để vòng sau.
- (Đã trả lời 06/12/2026) Tăng tốc: (1) chốt commit khi hết High/Critical, vòng sửa nhỏ chỉ dùng security-auditor; (2) bớt chạy lặp; (3) tăng tốc bộ test sau bước 10. Cách 4 (làm app Android song song trong worktree) chưa chọn.
- (Đã trả lời 06/12/2026) Sau 9b: sửa thêm rồi mới commit. Máy chủ: CHỈ DEMO trên máy cá nhân (không ra Internet).
- (Đã trả lời 05/12/2026) Bỏ nginx, Spring Boot tự làm TLS. Việc lớn hoãn (mã hóa stream, R10, L2, L6, R12): để sau.
- (Đã trả lời 04/12/2026) Admin KHÔNG duyệt đơn nghỉ; commit TÁCH nhiều commit, không push.

## Phát hiện bảo mật chưa xử lý
Theo review CHỐT bước 11b (06/12/2026): KHÔNG CHẶN COMMIT. CÒN: U2 (tài liệu, chấp nhận cho demo), U9 (Info, chờ android-dev), R7, R10/M4, L2, L6, R12 (để sau).

| Mức | Mã | Mô tả ngắn | Vị trí | Hướng sửa |
|---|---|---|---|---|
| ĐÃ SỬA (06/12) | V1 | `application.yml` vẫn đặt `check-in-per-minute: 20`, `general-per-minute: 120`, `download-per-minute: 30` → đè mặc định mới 300/1200/300 của U4; chạy thật vẫn 429 hàng loạt sau NAT; api-contract:13, README:86 ghi sai. Test chỉ dùng `AppProperties.RateLimit()` nên không thấy. Compose không truyền được `APP_RATE_LIMIT_TRUSTED_NAT_CIDRS` | `src/main/resources/application.yml:116-123` (ĐÃ XÁC NHẬN), `config/AppProperties.kt:57-63`, `docker-compose.yml` | SỬA TRƯỚC COMMIT – xem "Bước tiếp theo" mục 3 |
| ĐÃ SỬA (06/12) | N1 | Loạt đổi mật khẩu đồng thời lách khóa (khóa không tăng version) | `user/UserRepository.kt` changePasswordIfUnchanged, `auth/AuthService.kt` | UPDATE thêm `locked_until IS NULL OR <= :now`; null mà đang khóa → 403 ACCOUNT_LOCKED. Test N1 đỏ-trước/xanh |
| ĐÃ SỬA (06/12) | N2 | Đổi mật khẩu thành công không xóa bộ đếm sai | như trên | `failed_attempts = 0`. Test N2 đỏ-trước/xanh |
| ĐÃ GHI TÀI LIỆU | N3 | Trần đồng thời NAT theo từng IP, không chung cả dải | README "Không thay được" | Chỉ khai IP cổng NAT /32; ngân sách chung cho dải: để sau |
| ĐÃ SỬA (b13) | I1 | Hai lượt thu hồi thiết bị đồng thời vẫn audit trùng (findById không khóa) | `device/DeviceService.kt:76-82` | PESSIMISTIC_WRITE hoặc UPDATE … WHERE status <> 'REVOKED' RETURNING |
| ĐÃ SỬA (b13) | I2 | Check-in trùng đồng thời → DataIntegrityViolation 409 CONFLICT, không audit | `attendance/CheckInService.kt:52-57` | Bắt quanh saveAndFlush → ApiException ALREADY_CHECKED_IN |
| Info | I3 | FOR SHARE liên tục có thể làm đóng phiên chờ (lý thuyết) | `attendance/CheckInService.kt:136` | Chấp nhận |
| ĐÃ SỬA (b12) | X1 | Đóng phiên đua với check-in chưa commit → closeInternal ghi ABSENT trùng → vi phạm UNIQUE, cả giao dịch đóng bị hủy (409, phiên vẫn mở tới lần bấm lại/tự đóng ~1 phút). Cùng kiểu (chưa xác nhận): SessionService.adjust, LeaveRequestService.review:293-298 (findForUpdate trả null không khóa) | `attendance/SessionService.kt:171-173`, `attendance/CheckInService.kt:91,106` | Check-in lấy phiên FOR SHARE trước khi ghi, hoặc ABSENT bằng INSERT … ON CONFLICT DO NOTHING; adjust/review: upsert hoặc thử lại |
| ĐÃ SỬA (b12) | X2 | Đổi mật khẩu sai mật khẩu hiện tại không tăng bộ đếm khóa, không audit → token lộ đoán ~150 lần/15 phút không dấu vết | `auth/AuthService.kt:164-166` | Transaction ngắn như recordFailedPassword: tăng đếm, khóa theo ngưỡng, audit PASSWORD_CHANGE_FAILED |
| ĐÃ SỬA (b12) | X3 | Nhiều check-in bị từ chối không audit (INVALID_PIN, 404 không thuộc lớp, SESSION_CLOSED, LOCATION_*…) – trái luật CLAUDE.md | `attendance/CheckInService.kt:154` | Audit mọi ApiException trong processCheckIn kèm mã; tối thiểu thêm INVALID_PIN + 404 vào SUSPICIOUS |
| ĐÃ SỬA (b12) | X5 | Tìm user admin: `%`/`_` trong q không escape (không phải injection) | `user/UserService.kt:60`, `user/UserRepository.kt` | Escape `\ % _` + `ESCAPE '\'` |
| ĐÃ SỬA (b12) | X6 | Thu hồi thiết bị đã REVOKED vẫn 200 + audit trùng | `device/DeviceService.kt:71` | 409 NOT_ACTIVE hoặc no-op không audit (sửa cùng W1) |
| Chấp nhận | X4 | 4 endpoint công khai AuthController không có @PreAuthorize – quyết định R11 có chủ ý, PreAuthorizeCoverageTest kiểm chúng KHÔNG có, SecurityConfig permitAll đúng 4 đường | `auth/AuthController.kt` | Giữ nguyên |
| ĐÃ SỬA (b12) | W1 | Thu hồi máy ACTIVE xong thì máy đăng ký tiếp theo tự ACTIVE (không chờ admin duyệt) → người biết mật khẩu điểm danh hộ ngay sau khi bị thu hồi | `device/DeviceService.kt:26-34,70-76` | Chỉ tự kích hoạt khi user CHƯA TỪNG có thiết bị; còn lại PENDING; test thu hồi→đăng ký lại = PENDING, check-in 403; cập nhật api-contract |
| ĐÃ SỬA (b12) | W2 | Lỗi OUT_OF_RANGE trả khoảng cách chính xác → tam giác hóa tọa độ lớp | `attendance/CheckInService.kt:146` | Bỏ số mét hoặc làm tròn thô |
| ĐÃ GHI TÀI LIỆU | W3 | signedMessage không ký accuracy/mock/rooted/emulator/integrityToken | `attendance/dto/AttendanceDtos.kt:109-116` | Ghi tài liệu hoặc ký khi làm Play Integrity |
| ĐÃ SỬA (b13) | W4 | PasswordChangeRequiredFilter vẫn cho PUT /api/me khi chưa đổi mật khẩu tạm | `security/PasswordChangeRequiredFilter.kt` | Chỉ cho GET /api/me |
| ĐÃ SỬA (b12) | V2 | Hệ số NAT ×10 nâng trần đồng thời 8→80 > threads.max 50 và nhân cả bucket AUTH/TOKEN: 1 máy trong dải tin cậy nhỏ giọt 50 `POST /api/auth/refresh` → hết luồng | `common/ConcurrencyLimits.kt:142`, `common/NatPolicy.kt:230` | Kẹp `min(scale, threads.max/2)`; hệ số riêng nhỏ (2–3) cho trần đồng thời; không nhân AUTH/TOKEN; cảnh báo README |
| ĐÃ SỬA (b13) | V3 | Request token sai/hết hạn tới endpoint đã xác thực chỉ còn trần IP (1200/phút sau V1); `/actuator/health` permitAll trên cổng chính khi bootRun → ping DB 20 lần/giây | `common/RateLimitFilter.kt:122-129`, `common/UserRateLimitFilter.kt:33-36` | Đếm riêng 401 theo IP với trần thấp, hoặc ghi tài liệu |
| ĐÃ GHI TÀI LIỆU | V4 | Valve + trần extension/trailer có lẽ không áp cho cổng quản trị 8081 (customizer không sang child context); suy từ bytecode | `config/TomcatBodyHardening.kt:54-56` | Ghi tài liệu hoặc test socket thô 8081 |
| ĐÃ SỬA (b13) | V5 | NatPolicy chặn `/0` nhưng nhận `0.0.0.0/1`+`128.0.0.0/1`, `::/1` | `common/NatPolicy.kt:215` | Tiền tố tối thiểu (≥/8 IPv4, ≥/32 IPv6) hoặc cảnh báo |
| Info | V6 | Valve đóng keep-alive cả với request hợp lệ chưa đọc tới byte cuối (epilogue multipart) – chỉ mất keep-alive | `config/TomcatBodyHardening.kt:43-46` | Chấp nhận |
| ĐÃ SỬA (b13) | V7 | (có từ trước) Access token còn dùng được ≤ 15 phút sau khi admin vô hiệu hóa/đặt lại mật khẩu | `config/SecurityConfig.kt:49-57` | Claim `ver` = users.version kiểm theo request (cache ngắn) hoặc access-ttl ~5 phút |
| Medium (nếu ra Internet) | U2 | Cạn kết nối ở pha đọc header; chỉ có tài liệu (README, lệnh mẫu iptables connlimit chưa thử) | `application.yml` | Chấp nhận cho demo |
| Info | U9 | logout song song refresh → audit giả / token mới còn sống; đã ghi api-contract | `auth/TokenService.kt` | android-dev tuần tự hóa logout cùng refresh |
| Low | R7 | submit vẫn inspect/mã hóa/ghi tệp trong transaction | `leave/LeaveRequestService.kt:83,136` | Để sau |
| Low | R10/M4 | Owner DB superuser, mật khẩu trong container api; hash chain không khóa | compose, V3 | Để sau |
| Low | L2 | AES-GCM không AAD (test `@Disabled`) | `crypto/CryptoService.kt` | Để sau |
| Low | L6 | File mồ côi khi CASCADE | V2 | Để sau |
| Info | R12 | Hạn mức theo byte bản rõ | `leave/LeaveRequestService.kt:112` | Để sau |

(Đường dẫn code viết tắt tính từ `backend/src/main/kotlin/vn/edu/actvn/kstudy/api/`.)

## Trạng thái
- Git: nhánh `chore/claude-agent-setup`, HEAD `b0bd3bf` (11 commit trên `fa62d38`), CHƯA push. Chưa commit: chỉ `.claude/TIEN-DO.md` (cố ý). Không có `.env`, khóa, chứng chỉ trong repo.
- Test: 465 test, 0 trượt, 1 skipped (L2), 5m11s – chạy trên đúng cây đã commit (trừ một sửa comment sau đó).
- Agent: không có agent nào đang chạy.
- Bộ nhớ Claude: phạm vi demo; nhịp review (chốt khi hết High, ưu tiên tốc độ, làm song song).

## Lịch sử
- 06/12/2026 khuya – Bước 14 (người dùng giao): viết docs/security-matrix.md; làm phía Android (pinning, Keystore, device binding, root/emulator/Developer Options, mock, FLAG_SECURE, R8) + backend developerOptions, DEVICE_KEY_IN_USE (V7). Đã review, commit 07/12 (3 commit, không push)
- 06/12/2026 – Xong bước 8 (backend-dev); tự kiểm 282 test, 281 đạt, 1 skipped; checksum mới. Bắt đầu bước 9: test-engineer + security-auditor song song (chạy nền)
- 06/12/2026 – Xong 9b (security-auditor): không chặn commit (LAN); U1–U9 mới; hỏi người dùng commit ngay hay sửa thêm; chờ test-engineer 9
- 06/12/2026 – Người dùng chọn sửa thêm trước commit; chỉ demo máy cá nhân. Viết `buoc10-sua-lan-5.md`; chờ test-engineer 9 xong mới chạy backend-dev
- 06/12/2026 – Xong bước 9 (test-engineer): 356 test, 354 đạt, 2 skipped; phát hiện F1. Tự kiểm khớp. Bắt đầu bước 10: backend-dev (chạy nền)
- 06/12/2026 – Người dùng chọn tăng tốc cách 1 + 2 ngay, cách 3 sau bước 10; cập nhật Bước tiếp theo
- 06/12/2026 – Xong bước 10 (backend-dev): 410 test, 409 đạt, 1 skipped; tự kiểm nhẹ OK. Bắt đầu song song 10c (test-engineer tăng tốc test) + 11b (security-auditor chốt)
- 06/12/2026 – Cả 10c và 11b bị ngắt do giới hạn 5 giờ của API (đặt lại 15:40); 15:50 gửi tin cho hai agent chạy tiếp
- 06/12/2026 – Xong 11b (security-auditor): KHÔNG chặn commit; V1 (Medium, yml đè trần U4 – đã xác nhận), V2–V7
- 06/12/2026 – Người dùng chọn sửa V1 trước commit (sau khi 10c xong)
- 06/12/2026 16:12 – Tạm dừng: dừng test-engineer 10c giữa chừng (9 file test + build.gradle.kts đã sửa, biên dịch được, chưa chạy test); còn 10c, V1, rồi test đủ + review + commit
- 06/12/2026 – Tiếp tục: git và checksum khớp lúc tạm dừng; người dùng chọn bỏ bước 11 và cho xóa `backend/nginx/` (đã xóa); chạy lại test-engineer 10c (nền)
- 06/12/2026 – Người dùng: "tăng tốc, tốn token hơn cũng được" → làm song song. Xong V1 (đỏ-trước/xanh, checksum main-sums-after-v1.txt); 10c vẫn chạy nền
- 06/12/2026 – Soạn + kiểm biên dịch kế hoạch tách commit (ke-hoach-commit.md); chạy nền song song /code-review và /security-review
- 06/12/2026 – /security-review (rà tay vì repo không có remote): KHÔNG Critical/High; bí mật sạch; W1 (Medium, thu hồi máy → máy mới tự ACTIVE), W2 Low, W3–W4 Info → vòng sau
- 06/12/2026 – /code-review: KHÔNG High/Critical; X1, X2 Medium, X3, X5, X6 Low → vòng sau; X4 chấp nhận (R11). Chờ 10c
- 06/12/2026 – Người dùng: "làm nốt, tự quyết". Giao backend-dev bước 12 (W1, X6, X2, X3, X1, W2, X5, V2) trên bản sao scratchpad, song song với 10c
- 06/12/2026 – Xong bước 12 (backend-dev, bản sao): chép 18 tệp về backend/; chạy nền security-auditor rà bước 12; 10c vẫn chạy
- 06/12/2026 – security-auditor rà b12: 8 mục ĐÓNG, không chặn commit; N1–N2 (Low) tôi sửa ngay (đỏ-trước/xanh trên bản sao), N3 ghi README, I1–I4 Info
- 06/12/2026 20:4x – Dừng 10c (treo/chậm, không thêm sửa). Bắt đầu chạy `./gradlew cleanTest test` đủ một lần (log scratchpad/full-test.log)
- 06/12/2026 21:xx – Lượt test đủ đầu: LeaveAbuseTest trượt hàng loạt do container dùng chung bị đóng (lỗi 10c) → sửa TestcontainersConfiguration (Jdbc+Flyway ConnectionDetails); 4 lớp then chốt xanh; chạy lại test đủ
- 06/12/2026 tối – Test đủ xanh (438/0/1, 3m22s). Commit 5 phần (4a8975b…d112284), không push. Còn: vòng sửa V3, V7, I1, I2… và lộ trình Android
- 06/12/2026 tối – Bước 13: tôi sửa I1, I2, W4, V5 (+tài liệu W3, V4) trên cây chính; backend-dev làm V7, V3 trên bản sao b13 song song
- 06/12/2026 tối – Gộp b13 (V7, V3) về cây chính; chạy test đủ + security-auditor rà b13 song song
- 06/12/2026 tối – security-auditor rà b13: không chặn; sửa M1, M2, L1, L2, L3 + 2 Info; sửa 2 test xung đột W4/V7; chạy test đủ lần cuối
- 06/12/2026 khuya – Test đủ xanh (465/0/1). Commit bước 13 (4ed594c, 5c011dc, b0bd3bf), không push

## Kiểm thử E2E trên emulator (2026-12-07) – ĐÃ COMMIT (755e683, acab99d)
- Môi trường: AVD kstudy36 (headless) + backend Docker (compose.e2e.yml tắt reject-compromised-device), base URL https://10.0.2.2:8443/api/.
- Đạt: đăng nhập TLS + pin; token lưu mã hóa; dashboard/lớp/hồ sơ tải từ API; mở phiên (QR FLAG_SECURE → ảnh chụp đen); sv01 đăng ký máy ACTIVE, điểm danh PIN → PRESENT; lệch giờ ~1h → STALE_REQUEST + audit.
- Lỗi tìm thấy và đã sửa: thiếu /api/ trong base URL (build kiểm tra), kết nối keep-alive cũ (pool 8 s + thử lại GET một lần), lỗi tải không hiện (observer operationResult, bỏ giá trị cũ).
- Còn lại: khung giờ "04:00-05:30" TEMP TEST SLOT trong ScheduleUtils/ManageClassesFragment cần gỡ trước khi nộp; lịch học chỉ kiểm phía app (backend không chặn mở phiên ngoài giờ); đổi APP_SEED_PASSWORD (đã lộ trong transcript) – cần xóa volume DB hoặc đặt lại mật khẩu qua admin.

## Dọn việc còn lại (2026-12-07) – ĐÃ COMMIT (ec99c4c, 22eb5f9, 45008b8)
- Gỡ khung giờ thử nghiệm 04:00-05:30 khỏi app.
- Backend kiểm giờ học khi mở phiên: 409 OUTSIDE_SCHEDULE (ClassSchedule.kt); backend test 632 xanh.
- Đổi APP_SEED_PASSWORD không xóa dữ liệu: cập nhật hash 6 tài khoản mẫu còn dùng mật khẩu cũ, tăng token_version, xóa refresh token; mật khẩu mới chỉ nằm trong backend/.env.
- Trả lịch lớp 1 về "Thứ 2, Thứ 5 (07:30-09:00)". Đã tắt emulator và docker compose (giữ volume).
- Còn: APP_GEMINI_API_KEY nếu muốn dùng AI.
