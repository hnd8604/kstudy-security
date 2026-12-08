-- Kstudy: phân quyền role ứng dụng (không phải superuser).
--
-- Mô hình hai role:
--   * role CHỦ SỞ HỮU (POSTGRES_USER/DB_USER): chạy Flyway, sở hữu bảng. Chỉ dùng lúc migrate.
--   * role ỨNG DỤNG (${app_role}, mặc định kstudy_app): ứng dụng chạy bằng role này. Không phải superuser, không sở hữu bảng,
--     nên KHÔNG tắt được trigger audit_logs, không DROP/ALTER/TRUNCATE được, và trên audit_logs chỉ có SELECT + INSERT
--     (không UPDATE/DELETE): có lộ mật khẩu DB của ứng dụng cũng không sửa hay xóa được nhật ký.
--
-- Role phải được tạo TRƯỚC khi chạy migration này (docker/db-init/01-app-role.sh lo việc đó khi tạo database lần đầu).
-- Thiếu role thì dừng ngay với thông báo rõ ràng, thay vì bỏ qua rồi để ứng dụng chạy sai quyền.

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '${app_role}') THEN
        RAISE EXCEPTION 'Chưa có role ứng dụng "${app_role}". Tạo role (LOGIN, không superuser) rồi chạy lại, xem docker/db-init/01-app-role.sh';
    END IF;
END
$$;

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE ON SCHEMA public TO ${app_role};

-- Bảng nghiệp vụ: đọc/ghi bình thường
GRANT SELECT, INSERT, UPDATE, DELETE ON
    users, refresh_tokens, devices, classes, class_members,
    attendance_sessions, attendance_records,
    leave_requests, leave_request_attachments
    TO ${app_role};

-- Nhật ký: chỉ thêm và đọc
GRANT SELECT, INSERT ON audit_logs TO ${app_role};

-- Sequence (cột identity, và sequence tạo sau này)
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO ${app_role};

-- Bảng/sequence do role chủ sở hữu tạo trong các migration sau này tự động được cấp quyền đọc/ghi.
-- Bảng kiểu nhật ký (chỉ thêm) trong tương lai phải tự REVOKE UPDATE, DELETE ngay trong migration tạo ra nó.
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO ${app_role};
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO ${app_role};
