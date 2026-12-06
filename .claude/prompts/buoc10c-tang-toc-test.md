# Yêu cầu giao cho agent test-engineer – Bước 10c: tăng tốc bộ test backend (không đổi hành vi)

Đọc CLAUDE.md, rồi `.claude/TIEN-DO.md`. Hiện trạng: `cd backend && ./gradlew cleanTest test` → 105 lớp, 410 test, 409 đạt, 0 trượt, 1 skipped (L2, cố ý), mất ~10m44s. Người dùng muốn bộ test chạy nhanh hơn để vòng dev → test → review ngắn lại. Máy: 16 lõi, RAM 14 GB nhưng chỉ ~3 GB trống.

> **Chạy lại (lần trước bị dừng lúc 06/12/2026 16:10 khi người dùng tạm dừng).** Mốc ĐÃ ĐO: `./gradlew cleanTest test` = 10m45s, 410 test (409 đạt, 1 skipped L2) – không cần đo lại mốc thời gian, nhưng nếu cần số context/lớp chậm nhất thì đọc `build/test-results/test/*.xml` sẵn có hoặc đo lại. Lần trước đã sửa (chưa chạy test, `compileTestKotlin` biên dịch được): `backend/build.gradle.kts` (khối test + task `fastTest`), `src/test/resources/application-test.yml`, `IntegrationTest.kt`, `TestcontainersConfiguration.kt` (`.withReuse(true)`), `auth/LoginLockLifecycleTest.kt`, `auth/LoginLockConcurrencyTest.kt`, `tls/TlsTestBase.kt`, `db/AppRoleRuntimeTest.kt`, `common/ClientIpSpoofingTest.kt`. Đọc các sửa này trước, giữ cái đúng, hoàn thiện; chưa gắn `@Tag("slow")` cho lớp nào, chưa thử maxParallelForks. Lúc này KHÔNG có agent nào khác chạy song song.

**Mục tiêu:** giảm thời gian chạy MÀ KHÔNG mất test, không đổi ý nghĩa test, không làm test chập chờn, không sửa code chính.

## Được sửa
- `backend/src/test/**` (gồm `application-test.yml`, `TestcontainersConfiguration.kt`, `IntegrationTest.kt`, các lớp cơ sở như `LeaveAttackTestBase`, `ClientIpTestBase`, `tls/TlsTestBase.kt`).
- `backend/build.gradle.kts`: CHỈ khối cấu hình task test (`tasks.withType<Test>`, task mới `fastTest`). Không đổi dependency, plugin, phiên bản, cấu hình biên dịch.
- `backend/gradle.properties` nếu cần (vd `org.gradle.caching`, `org.gradle.parallel`). KHÔNG sửa `~/.testcontainers.properties` của người dùng; nếu cần bật reuse thì báo trong báo cáo dòng lệnh để người dùng tự thêm, và code phải chạy đúng cả khi chưa bật.
- KHÔNG sửa `src/main`, docker, compose, Dockerfile, scripts (code chính đã chụp checksum `.claude/prompts/main-sums-after-buoc10.txt`, sẽ bị so lại).

## Việc
1. **Đo mốc**: chạy `./gradlew cleanTest test` một lần, ghi tổng thời gian và 15 lớp chậm nhất (từ `time` trong `build/test-results/test/*.xml`), đếm số Spring context được tạo (log "Started ... in" hoặc bật `logging.level.org.springframework.test.context.cache=DEBUG` tạm thời).
2. **Tái dùng Spring context**: tìm các lớp có `@SpringBootTest(properties=…)`, `@TestPropertySource`, `webEnvironment = RANDOM_PORT`, `@MockitoBean`/`@MockBean`, `@Import` riêng khiến mỗi lớp một context. Gom các lớp có cấu hình tương đương về cùng một lớp cơ sở / cùng tập property (khi không làm sai ý test), ví dụ các test trần IP/người dùng/timeout dùng cùng bộ giá trị. Không gộp những lớp cố ý cần cấu hình khác (threads.max=6, connection-timeout=2s, pool=1…). Mục tiêu: số context giảm rõ rệt.
3. **Testcontainers**: một container Postgres dùng chung cho cả lần chạy (singleton/`@ServiceConnection` dùng chung), `.withReuse(true)` an toàn khi reuse chưa bật. Nếu test nào cần DB sạch thì giữ cơ chế dọn dữ liệu hiện có, đừng tạo container riêng.
4. **Tag `slow`**: gắn `@Tag("slow")` cho test cố ý chờ thời gian thật (SlowRequestBody*, SlowBody*, BodyAfterRejection, MultipartMixedRejected phần nhỏ giọt, tls/*, ErrorBodyContract, FilterOrder… – xác định theo số đo bước 1, ngưỡng gợi ý ≥ 5s/lớp). Thêm task `fastTest` loại tag `slow`; task `test` vẫn chạy ĐỦ mọi test (kể cả slow).
5. **Song song**: thử `maxParallelForks = 2` (không hơn, vì RAM). Nếu dùng: mỗi fork phải có container/DB riêng hoặc schema riêng, các test dùng cổng cố định/biến toàn cục phải an toàn. Nếu gây chập chờn hoặc thiếu RAM thì bỏ và ghi lý do. Có thể chỉnh `jvmArgs`/heap test hợp lý.
6. **Kiểm chứng**:
   - `./gradlew cleanTest test` 2 lần liên tiếp: cả 2 lần đủ 410 test (hoặc hơn), 409 đạt, 0 trượt, 1 skipped (L2) – đếm từ XML. So danh sách tên test trước/sau: KHÔNG được mất test nào (đổi tên lớp do gộp thì liệt kê ánh xạ).
   - `./gradlew cleanTest fastTest` 1 lần: ghi thời gian và số test.
   - Chạy lại `SPRING_DATASOURCE_HIKARI_MAXIMUMPOOLSIZE=1 SPRING_DATASOURCE_HIKARI_CONNECTIONTIMEOUT=3000 ./gradlew cleanTest test --tests '*AttendanceSecurityTest*'` phải xanh.
   - `sha256sum -c ../.claude/prompts/main-sums-after-buoc10.txt` phải khớp hết.

## Ràng buộc
Không đụng app/. Không commit. Không thử xóa backend/nginx/. Comment tiếng Việt. Không `@Disabled` thêm. Nếu một tối ưu đòi đổi ý nghĩa test thì bỏ tối ưu đó.

## Báo cáo
Thời gian trước/sau cho `test` và `fastTest`; số context trước/sau; từng thay đổi (file) và tác dụng đo được; tối ưu đã thử mà bỏ và lý do; danh sách test trước/sau khớp; dòng lệnh người dùng cần thêm (nếu có, ví dụ bật testcontainers reuse).
