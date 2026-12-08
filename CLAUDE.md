# Kstudy – Hệ thống điểm danh an toàn

## Kiến trúc
- app/: Android (Kotlin, View/Fragment). KHÔNG dùng Firebase dưới mọi hình thức (đang trong quá trình gỡ Firestore, Firebase AI, App Check).
- backend/: Spring Boot 4, Kotlin, PostgreSQL, Flyway. Package gốc vn.edu.actvn.kstudy.api.
- Hợp đồng API: docs/api-contract.md. Đổi API thì cập nhật file này trước.
- Bảng cơ chế bảo mật: docs/security-matrix.md.
- Hướng dẫn agent/skill và lộ trình: docs/huong-dan-agent-skill.md.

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
- Commit bằng skill /git-commit (Conventional Commits) sau khi đã chạy /code-review và /security-review.
