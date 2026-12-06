# Kế hoạch tách commit (soạn 06/12/2026, chạy sau khi test đủ + /code-review + /security-review)

Toàn bộ `backend/` chưa từng commit, nên các "sửa lỗi bảo mật" (bước 1–10, V1) nằm lẫn trong cùng tệp với code gốc
→ KHÔNG tách được commit (d) "sửa lỗi bảo mật" riêng mà mỗi commit vẫn biên dịch được. Đề xuất: gộp (d) vào (a)/(c),
liệt kê các mã đã sửa (H1, M1–M4, L1–L5, R1–R14, S1–S10, T1–T12, U1–U8, F1, V1) trong thân commit. Báo người dùng điều này lúc commit.

Thứ tự (mỗi commit nên biên dịch được; (a) phải tự đứng được, nên filter/hardening ở common/ và config/ đi cùng (a)):

(ĐÃ KIỂM 06/12 trên bản sao scratchpad: phân nhóm dưới đây làm commit 1 biên dịch được cả main lẫn test – `compileKotlin compileTestKotlin` exit 0.)

1. `feat(backend): add Spring Boot attendance API with security hardening`
   - backend/{build.gradle.kts, settings.gradle.kts, gradlew, gradlew.bat, gradle/, .gitignore, .gitattributes}
   - src/main/kotlin/.../api/ TRỪ leave/  (GIỮ config/TlsFailFastListener.kt: KstudyApiApplication tham chiếu trực tiếp)
   - src/main/resources/application.yml và CẢ 5 migration V1–V5 (V3 GRANT trên leave_requests → V2, V4 phải có trước)
   - src/test/: resources/, IntegrationTest, TestcontainersConfiguration, TestKstudyApiApplication, attendance/, audit/, auth/, config/, crypto/, db/, security/,
     common/ TRỪ 13 tệp dùng LeaveAttackTestBase (ở commit 2); attendance/ TRỪ SessionCloseRaceTest (ở commit 2)
2. `feat(leave): add leave requests with encrypted attachments`
   - src/main/kotlin/.../api/leave/, src/test/.../leave/
   - 13 test common/ phụ thuộc đơn nghỉ: BodyAfterRejectionTest, ConcurrentRequestLimitReleaseTest, ConcurrentRequestLimitTest, ErrorBodyContractTest,
     FilterOrderTest, JsonLimitsEndToEndTest, MalformedMultipartTest, PagingLimitsTest, RequestBodyLimitTest, SlowRequestBodyTest, TextPatternsTest,
     UploadConcurrencyFilterTest, ValidTrafficNotBlockedTest
   - attendance/SessionCloseRaceTest.kt (bước 12; import leave.LeaveRequest)
3. `build(backend): run HTTPS directly in Spring Boot with Docker Compose`
   - Dockerfile, docker-compose.yml, .dockerignore, .env.example, docker/, scripts/, application-tls.yml, src/test/.../tls/, README.md
4. `docs: add API contract and update agent guide` – docs/api-contract.md, docs/huong-dan-agent-skill.md
5. `chore(claude): add pause/resume skills and agent prompts` – .claude/skills/{tam-dung,hoan-thanh}, .claude/prompts/
   (.claude/TIEN-DO.md: hỏi người dùng có commit không – là nhật ký phiên làm việc)

Commit 1 đã kiểm biên dịch; commit 2, 3 chỉ thêm tệp lá (không ai ngoài nhóm tham chiếu) nên biên dịch theo. Commit cuối = cây đã chạy test đủ.
Không push.
