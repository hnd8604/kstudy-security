# Hướng dẫn dựng hệ thống agent + skill cho Kstudy (không dùng Firebase)

> Skill lấy từ [skills.sh](https://skills.sh) (cài bằng CLI `npx skills`). Danh sách dưới đây đã được đọc nội dung SKILL.md và kiểm tra tên bằng `npx skills find` / `--list` vào ngày 04/12/2026.

## 0. Hiện trạng repo

- `app/`: Android (Kotlin, View/Fragment), đang dùng **Firestore, Firebase AI (Gemini), App Check**. Phải gỡ hết.
- `backend/`: Spring Boot 4 + Kotlin + PostgreSQL + Flyway (chưa commit). Đã có: auth/JWT/refresh token, bcrypt, `PasswordPolicy`, AES-256-GCM + HMAC lookup (`crypto/`), audit log hash chain (`audit/AuditService.kt`), `RateLimitFilter`, `AccessGuard` chống IDOR, quản lý user.
- **Lưu ý:** `security/AccessGuard.kt` import package `classroom` chưa tồn tại, nên backend **hiện chưa build được**. Việc đầu tiên là viết module `classroom`.

## 1. Thay Firebase bằng gì

| Firebase | Thay bằng | Ghi chú cho báo cáo |
|---|---|---|
| Firestore | REST API Spring Boot + PostgreSQL | Truy vấn tham số hóa (JPA), RBAC + AccessGuard |
| Firebase Auth | JWT (access 15 phút) + refresh token băm SHA-256, bcrypt | Đã có trong `auth/` |
| FCM push | WorkManager gọi `GET /api/notifications?since=` mỗi ~15 phút, hiện bằng NotificationCompat. Màn hình phiên đang mở thì polling 2 giây hoặc SSE | Không phụ thuộc bên thứ ba |
| Firebase AI (Gemini) | `POST /api/ai/...` ở backend gọi Gemini API, key nằm trong `.env` của server | Key không còn trong APK; có JWT + rate limit |
| App Check / Play Integrity | Device binding (khóa EC P-256 trong Android Keystore, ký challenge) + phát hiện root/emulator/mock location | Bảng `devices` đã có |
| Firebase Storage (minh chứng đơn nghỉ) | Lưu file trên server (ngoài webroot), kiểm tra MIME/kích thước, đặt tên file ngẫu nhiên | Chống upload mã độc, path traversal |

## 2. Agent và skill khác nhau thế nào

- **Subagent** (`.claude/agents/<tên>.md`): một "người" riêng, có ngữ cảnh và bộ tool riêng. Dùng để tách vai trò (ví dụ người review không được sửa code). Gọi bằng câu "dùng agent security-auditor để…" hoặc `@security-auditor`.
- **Skill** (`.claude/skills/<tên>/SKILL.md`): một bộ kiến thức/quy trình. Claude tự nạp khi mô tả khớp việc đang làm, hoặc bạn gõ `/tên-skill`.
- **Gắn skill vào agent:** dùng trường `skills:` (dạng danh sách YAML) trong frontmatter của agent. Toàn bộ nội dung skill được nạp vào agent ngay khi agent khởi động. Agent **không** tự kế thừa skill của phiên chính qua trường này, nhưng vẫn gọi được skill khác qua tool `Skill` nếu `tools` có `Skill`.
- Skill có `disable-model-invocation: true` (ví dụ `grill-me`) **không** gắn vào agent được, chỉ gõ tay ở phiên chính.
- Nạp sẵn cũng tốn ngữ cảnh: mỗi agent chỉ nên nạp sẵn 3–5 skill cốt lõi, các skill còn lại để agent tự gọi khi cần.

## 3. Danh sách skill chọn từ skills.sh (22 skill)

| Skill (`owner/repo@skill`) | Lượt cài | Dùng cho | Gắn vào agent |
|---|---|---|---|
| `obra/superpowers@writing-plans` | 326K | Lập kế hoạch nhiều bước trước khi code | phiên chính |
| `obra/superpowers@systematic-debugging` | 360K | Tìm nguyên nhân gốc khi test đỏ / lỗi | backend-dev, android-dev |
| `obra/superpowers@verification-before-completion` | 302K | Bắt chạy lệnh kiểm tra trước khi báo "xong" | backend-dev, android-dev |
| `obra/superpowers@test-driven-development` | 302K | Red–green–refactor | test-engineer |
| `mattpocock/skills@grill-me` | 1.7M | Bị "phỏng vấn" để soi kỹ thiết kế (chỉ gõ tay) | phiên chính |
| `github/awesome-copilot@git-commit` | 49.8K | Commit theo Conventional Commits, tách commit theo từng thay đổi, chặn commit file bí mật, không push, không sửa lịch sử | phiên chính (`/git-commit`) |
| `github/awesome-copilot@kotlin-springboot` | 9.9K | Spring Boot viết bằng Kotlin | backend-dev |
| `affaan-m/ecc@springboot-patterns` | 16K | Kiến trúc controller/service/repository | backend-dev |
| `affaan-m/ecc@api-design` | — | Đặt tên resource, mã lỗi, phân trang | backend-dev (gọi khi cần) |
| `kotlin/kotlin-agent-skills@kotlin-backend-jpa-entity-mapping` | 2K | Entity JPA trong Kotlin, N+1, lazy (của JetBrains) | backend-dev |
| `google-gemini/gemini-skills@gemini-api-dev` | 29.6K | Gọi Gemini API từ backend (proxy AI). Ví dụ trong skill viết bằng Python/TypeScript, backend Kotlin chỉ dùng phần REST và quy tắc chọn model | backend-dev (gọi khi cần) |
| `affaan-m/ecc@springboot-tdd` | 13.9K | JUnit 5, MockMvc, Testcontainers | test-engineer |
| `android/skills@testing-setup` | 3.8K | Chiến lược test Android (của Google) | test-engineer |
| `affaan-m/ecc@kotlin-coroutines-flows` | 13.5K | Coroutine/Flow khi gọi API trên Android | android-dev |
| `android/skills@android-permissions-security` | 1.7K | Quyền vị trí/camera, IPC (của Google) | android-dev |
| `android/skills@android-intent-security` | 2.9K | Intent/Activity exported, PendingIntent (của Google) | android-dev |
| `android/skills@r8-analyzer` | — | Rà keep rules R8/ProGuard (yêu cầu làm rối mã) | android-dev (gọi khi cần) |
| `affaan-m/ecc@springboot-security` | 14.8K | Authn/authz, validation, headers, rate limit, secrets | security-auditor |
| `trailofbits/skills@audit-context-building` | — | Hiểu giả định/bảo đảm của code trước khi săn lỗi | security-auditor |
| `trailofbits/skills@differential-review` | 12.4K | Review bảo mật trên diff/commit, ra báo cáo markdown | security-auditor |
| `trailofbits/skills@sharp-edges` | — | Cấu hình nguy hiểm, API dễ dùng sai, crypto | security-auditor (gọi khi cần) |
| `openai/skills@security-threat-model` | 10.2K | Viết threat model (STRIDE-like) cho báo cáo | security-auditor (gọi khi cần) |

**Những mảng không có skill đáng tin trên skills.sh** (chỉ có repo vài chục lượt cài, chưa ai kiểm chứng): SSL pinning, phát hiện root/emulator, WorkManager, Retrofit, Flyway, QR động / geofence. Các phần này dựa vào luật trong `CLAUDE.md` và thiết kế ở mục 7. Nếu vẫn muốn thử, ví dụ `krutikjain/android-agent-skills@android-networking-retrofit-okhttp`, thì **đọc hết SKILL.md trước khi cài**.

> **Cảnh báo bảo mật (đáng đưa vào báo cáo):** skill là đoạn chỉ dẫn mà agent sẽ làm theo, nên nó cũng là một kênh tấn công chuỗi cung ứng. Ngay trên skills.sh có repo `trailofbits/overtly-malicious-skills`, làm ra để minh họa skill độc hại. Luôn chạy `--list` và đọc SKILL.md trước khi cài, và **không** dùng `--bypass-audit`.

## 4. Lệnh cài

Yêu cầu Node.js ≥ 22.20. Chạy ở **thư mục gốc repo**. Skill được cài vào `.claude/skills/` của dự án, và `skills-lock.json` ghi lại phiên bản để cả nhóm cài lại giống nhau bằng `npx skills install`.

```bash
cd ~/Documents/kstudy-security
export DISABLE_TELEMETRY=1          # không gửi thống kê về skills.sh

# (tùy chọn) xem trước danh sách skill của một repo
npx skills add trailofbits/skills --list

npx skills add obra/superpowers -a claude-code -y \
  -s writing-plans systematic-debugging verification-before-completion test-driven-development
npx skills add mattpocock/skills -a claude-code -y -s grill-me
npx skills add github/awesome-copilot -a claude-code -y -s kotlin-springboot git-commit
npx skills add affaan-m/ecc -a claude-code -y \
  -s springboot-patterns api-design springboot-tdd springboot-security kotlin-coroutines-flows
npx skills add kotlin/kotlin-agent-skills -a claude-code -y -s kotlin-backend-jpa-entity-mapping
npx skills add google-gemini/gemini-skills -a claude-code -y -s gemini-api-dev
npx skills add android/skills -a claude-code -y \
  -s testing-setup android-permissions-security android-intent-security r8-analyzer
npx skills add trailofbits/skills -a claude-code -y \
  -s audit-context-building differential-review sharp-edges
npx skills add openai/skills -a claude-code -y -s security-threat-model

npx skills list        # kiểm tra: phải thấy 22 skill
```

Nếu `-s` không nhận nhiều tên sau một cờ, lặp lại cờ: `-s a -s b`. Repo `affaan-m/ecc` có vài skill trùng tên ở thư mục khác (`.kiro/`), nên sau khi cài hãy mở `.claude/skills/` xem có bị cài trùng không.

## 5. Cấu trúc thư mục sau khi xong

```
kstudy-security/
├── CLAUDE.md                    # đã tạo (nội dung ở mục 5.1)
├── skills-lock.json             # do npx skills sinh ra, nên commit
├── .claude/
│   ├── agents/                  # đã tạo (nội dung ở mục 6)
│   │   ├── backend-dev.md
│   │   ├── android-dev.md
│   │   ├── test-engineer.md
│   │   └── security-auditor.md
│   └── skills/                  # do npx skills cài
└── docs/
    ├── api-contract.md          # danh sách endpoint, backend và Android cùng bám vào
    └── security-matrix.md       # 13 cơ chế bảo mật → file code → test chứng minh
```

### 5.1. CLAUDE.md (mẫu)

```markdown
# Kstudy – Hệ thống điểm danh an toàn

## Kiến trúc
- app/: Android (Kotlin, View/Fragment). KHÔNG dùng Firebase dưới mọi hình thức.
- backend/: Spring Boot 4, Kotlin, PostgreSQL, Flyway. Package gốc vn.edu.actvn.kstudy.api.
- Hợp đồng API: docs/api-contract.md. Đổi API thì cập nhật file này trước.
- Bảng cơ chế bảo mật: docs/security-matrix.md.

## Lệnh
- Build + test backend: cd backend && ./gradlew test   (cần Docker cho Testcontainers)
- Chạy backend: cd backend && ./gradlew bootRun   (bí mật trong backend/.env, không commit)
- Build app: ./gradlew :app:assembleDebug

## Luật bảo mật (bắt buộc)
- Mọi endpoint có @PreAuthorize theo vai trò; mọi classId/sessionId từ client đi qua AccessGuard (trả 404, không 403).
- Id người dùng hiện tại lấy từ AuthUser (token), không nhận từ request body.
- Chỉ dùng JPA/Spring Data hoặc query có tham số. Cấm nối chuỗi SQL.
- Dữ liệu nhạy cảm (email, sđt, tọa độ) lưu qua converter AES-256-GCM trong crypto/.
- Hành động nhạy cảm (sửa điểm danh, duyệt đơn, đổi quyền, check-in bị từ chối) phải gọi AuditService.
- DTO có @Valid + giới hạn độ dài; không trả entity ra ngoài.
- Không sửa migration đã có; đổi schema = file V{n+1}__*.sql mới.
- Không log mật khẩu, token, tọa độ thô.
- Android: token lưu bằng Keystore/EncryptedSharedPreferences, OkHttp CertificatePinner,
  FLAG_SECURE ở màn QR/hồ sơ, không hard-code URL http://.

## Quy ước
- Comment và thông báo lỗi bằng tiếng Việt.
- Mỗi module backend: entity, repository, service, controller, dto/, test tích hợp (Testcontainers).
```

## 6. Bốn subagent (gắn skill bằng `skills:`)

**`.claude/agents/backend-dev.md`**
```markdown
---
name: backend-dev
description: Viết và sửa code Spring Boot/Kotlin trong backend/. Dùng cho mọi việc thêm endpoint, entity, service, migration, proxy Gemini.
tools: Read, Edit, Write, Grep, Glob, Bash, Skill
model: sonnet
skills:
  - kotlin-springboot
  - springboot-patterns
  - kotlin-backend-jpa-entity-mapping
  - systematic-debugging
  - verification-before-completion
---
Bạn là lập trình viên backend của Kstudy. Trước khi viết: đọc CLAUDE.md, docs/api-contract.md
và một module mẫu (user/, auth/) để làm theo cùng khuôn. Cần thiết kế endpoint thì gọi skill
api-design; làm phần AI thì gọi skill gemini-api-dev.
Không đụng vào app/. Xong phải chạy `cd backend && ./gradlew test` và báo đúng kết quả.
```

**`.claude/agents/android-dev.md`**
```markdown
---
name: android-dev
description: Viết và sửa code Android trong app/: chuyển Firestore sang Retrofit, gỡ Firebase, SSL pinning, root/emulator, FLAG_SECURE, WorkManager.
tools: Read, Edit, Write, Grep, Glob, Bash, Skill
model: sonnet
skills:
  - kotlin-coroutines-flows
  - android-permissions-security
  - android-intent-security
  - systematic-debugging
  - verification-before-completion
---
Bạn là lập trình viên Android của Kstudy. Bám docs/api-contract.md. Khi chuyển một repository
trong app/src/main/java/.../data/repository/ sang API: giữ nguyên chữ ký hàm public để Fragment
ít phải sửa, xóa mọi import com.google.firebase. Khi cấu hình R8 thì gọi skill r8-analyzer.
Không đụng vào backend/. Xong phải chạy `./gradlew :app:assembleDebug` và báo kết quả.
```

**`.claude/agents/test-engineer.md`**
```markdown
---
name: test-engineer
description: Viết test, ưu tiên test tấn công (IDOR, replay QR, brute-force, injection, geofence, mock location) cho backend và app.
tools: Read, Edit, Write, Grep, Glob, Bash, Skill
model: sonnet
skills:
  - springboot-tdd
  - test-driven-development
  - testing-setup
---
Chỉ viết/sửa file test, không sửa code chính (thấy lỗi thì báo lại). Mỗi cơ chế trong
docs/security-matrix.md cần ít nhất một test chứng minh: gọi API lớp khác → 404, dùng lại QR → bị
từ chối, QR hết hạn / sai chữ ký, sai mật khẩu quá số lần → khóa, vượt rate limit → 429,
chuỗi SQL injection không tác dụng, tọa độ ngoài geofence / isMock=true → bị từ chối và có audit log.
```

**`.claude/agents/security-auditor.md`**
```markdown
---
name: security-auditor
description: Rà soát bảo mật code vừa viết theo docs/security-matrix.md. Chỉ đọc, không sửa file.
tools: Read, Grep, Glob, Bash, Skill
model: opus
skills:
  - audit-context-building
  - springboot-security
  - differential-review
---
Bạn là kiểm thử viên bảo mật. Kiểm tra RBAC, IDOR, injection, lộ dữ liệu nhạy cảm, thiếu audit
log, thiếu rate limit, xử lý token/QR, race condition. Soi cấu hình/crypto thì gọi skill sharp-edges;
phần Android thì gọi android-permissions-security, android-intent-security; khi được yêu cầu viết
threat model thì gọi security-threat-model.
Mỗi phát hiện ghi: file:dòng, mức độ, kịch bản khai thác cụ thể, cách sửa. Không sửa file.
```
(Agent này không có Edit/Write: người kiểm tra không tự sửa code, giống tách vai trò dev và QA.)

## 7. Thiết kế các cơ chế không có skill sẵn

- **QR động:** `payload = sessionId | step | nonce`, `step = floor(now / 15s)`, `sig = HMAC-SHA256(APP_QR_SECRET, payload)`. Server chấp nhận step hiện tại ±`grace-steps`. Dùng một lần: unique `(session_id, student_id)` + lưu nonce đã dùng. Chống chia sẻ mã cho người vắng: bắt buộc thêm GPS + device binding. PIN 6 ký tự tính từ cùng HMAC (cắt ngắn) và có rate limit riêng.
- **Device binding:** lần đăng nhập đầu, app sinh khóa EC P-256 trong Android Keystore và gửi public key lên. Mỗi lần check-in, app ký `challenge | sessionId | timestamp`, server kiểm chữ ký bằng key trong bảng `devices`. Đổi máy phải nhờ admin gỡ liên kết (có audit).
- **GPS / geofence:** server tính khoảng cách Haversine tới vị trí giảng viên lúc mở phiên. Từ chối khi quá bán kính, `accuracy > 150m`, `isMock=true` hoặc lệch giờ quá 60s. Tọa độ lưu bằng AES-GCM. Lần bị từ chối ghi audit `CHECKIN_REJECTED` bằng `AuditService.log` SAU KHI transaction điểm danh đã rollback (không lồng transaction REQUIRES_NEW: sẽ giữ hai connection cùng lúc).
- **Root/emulator/Developer Options:** app kiểm tra file `su`, build tags, `Build.FINGERPRINT`/`HARDWARE` của emulator, `Settings.Global.DEVELOPMENT_SETTINGS_ENABLED`, rồi gửi cờ lên server. Báo cáo cần ghi rõ: phía client chỉ là **tín hiệu**, quyết định nằm ở server.
- **SSL pinning:** OkHttp `CertificatePinner` + `network_security_config.xml`, pin SPKI SHA-256 của chứng chỉ server (Spring Boot tự chạy HTTPS, không có Nginx), kèm một pin dự phòng (CA).
- **Thông báo:** bảng `notifications` + `GET /api/notifications?since=`. WorkManager `PeriodicWorkRequest` 15 phút gọi API rồi hiện `NotificationCompat`. Backend có job `@Scheduled` tạo nhắc lịch và cảnh báo vắng quá số buổi.
- **Quên mật khẩu (không có dịch vụ email):** admin cấp mật khẩu tạm, bắt đổi khi đăng nhập (`must_change_password` đã có). Muốn tự phục hồi thì dùng OTP qua SMTP (Mailpit khi demo): mã băm, hết hạn 10 phút, giới hạn số lần thử.

## 8. Lộ trình làm

| # | Việc | Agent / skill chính |
|---|---|---|
| 0 | Viết `docs/api-contract.md` + `docs/security-matrix.md`, threat model | Plan mode + `/writing-plans`, `/grill-me`, security-auditor (`security-threat-model`) |
| 1 | Module `classroom` (lớp, thành viên, import Excel) để backend build lại được | backend-dev |
| 2 | Phiên điểm danh + QR động + PIN + GPS + check-in | backend-dev → test-engineer |
| 3 | Device binding + chống mock/root (phía server) | backend-dev → test-engineer |
| 4 | Đơn nghỉ + upload minh chứng; sửa điểm danh thủ công + audit | backend-dev |
| 5 | Thống kê, xuất Excel (Apache POI), thông báo, proxy Gemini | backend-dev (`api-design`, `gemini-api-dev`) |
| 6 | Android: Retrofit, lưu token, chuyển từng repository, gỡ Firebase | android-dev |
| 7 | Android: SSL pinning, root/emulator, FLAG_SECURE, R8, WorkManager | android-dev (`r8-analyzer`) |
| 8 | Docker Compose: Postgres + backend (Spring Boot tự chạy HTTPS/TLS, không Nginx) | backend-dev |
| 9 | Rà soát toàn bộ, gom minh chứng cho báo cáo | security-auditor (`differential-review`, `sharp-edges`), `/security-review` |

**Vòng lặp cho mỗi bước:**
1. Bật Plan mode (Shift+Tab), mô tả bước, duyệt plan.
2. Giao cho `backend-dev` / `android-dev` code.
3. Giao cho `test-engineer` viết test tấn công.
4. Giao cho `security-auditor` review, rồi sửa theo phát hiện.
5. Chạy `/code-review` và `/security-review` (có sẵn trong Claude Code), rồi gõ `/git-commit` ở phiên chính. Không gắn skill này vào agent nào, để chỉ code đã qua review mới được commit.

Câu lệnh mẫu: *"Dùng agent backend-dev làm bước 2 theo api-contract, sau đó dùng test-engineer viết test replay QR, cuối cùng dùng security-auditor review diff."*

## 9. Kiểm tra sau khi tạo xong

1. `npx skills list`: thấy 22 skill.
2. Mở Claude Code ở thư mục gốc, gõ `/agents`: thấy 4 agent. Gõ `/`: thấy các skill (ví dụ `/grill-me`).
3. Thử: *"dùng security-auditor review backend/src/main/kotlin/vn/edu/actvn/kstudy/api/auth"*. Agent phải chỉ đọc và trả về danh sách phát hiện, không sửa file nào.
4. Bước 1 coi là xong khi `cd backend && ./gradlew test` chạy xanh (hết lỗi thiếu package `classroom`).
