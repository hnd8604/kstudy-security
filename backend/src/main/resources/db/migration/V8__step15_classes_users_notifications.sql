-- Kstudy V8 (bước 15): lịch học/xóa mềm cho lớp, hồ sơ mở rộng cho người dùng, bảng thông báo. Không sửa V1-V7.

-- ---- Lớp học ----
-- schedule/start_date/end_date để trống được (lớp tạo trước V8); API tạo/sửa lớp bắt buộc schedule.
-- archived_at: xóa mềm. Lớp đã xóa mềm biến mất khỏi mọi danh sách và mọi truy cập theo id trả 404, dữ liệu điểm danh cũ giữ lại cho audit.
ALTER TABLE classes
    ADD COLUMN schedule        VARCHAR(100),
    ADD COLUMN start_date      DATE,
    ADD COLUMN end_date        DATE,
    ADD COLUMN absence_penalty NUMERIC(4, 2) NOT NULL DEFAULT 1.0,
    ADD COLUMN archived_at     TIMESTAMPTZ,
    ADD CONSTRAINT ck_classes_dates CHECK ((start_date IS NULL) = (end_date IS NULL) AND (start_date IS NULL OR start_date <= end_date)),
    ADD CONSTRAINT ck_classes_penalty CHECK (absence_penalty >= 0 AND absence_penalty <= 10);

-- ---- Người dùng ----
-- Ngày sinh và địa chỉ là dữ liệu cá nhân: mã hóa AES-256-GCM qua converter trong crypto/ (như email/điện thoại).
ALTER TABLE users
    ADD COLUMN gender            VARCHAR(10) CHECK (gender IN ('MALE', 'FEMALE', 'OTHER')),
    ADD COLUMN date_of_birth_enc TEXT,
    ADD COLUMN address_enc       TEXT,
    ADD COLUMN major             VARCHAR(100),
    ADD COLUMN class_name        VARCHAR(100),
    ADD COLUMN department        VARCHAR(100),
    ADD COLUMN degree            VARCHAR(100),
    ADD COLUMN subject           VARCHAR(100);

-- ---- Thông báo ----
-- Server tự tạo trong cùng transaction với sự kiện; (user_id, dedup_key) duy nhất nên tạo lại cùng sự kiện không nhân đôi.
CREATE TABLE notifications (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    type       VARCHAR(30)  NOT NULL CHECK (type IN ('SESSION_OPENED', 'ABSENCE', 'LEAVE_SUBMITTED', 'LEAVE_DECIDED')),
    title      VARCHAR(150) NOT NULL,
    body       VARCHAR(500) NOT NULL,
    dedup_key  VARCHAR(100) NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL,
    read_at    TIMESTAMPTZ,
    CONSTRAINT uq_notifications_dedup UNIQUE (user_id, dedup_key)
);
CREATE INDEX idx_notifications_user_id_desc ON notifications (user_id, id DESC);
-- Job dọn thông báo cũ (> 90 ngày) quét theo created_at
CREATE INDEX idx_notifications_created ON notifications (created_at);

-- Role ứng dụng (xem V3): ALTER DEFAULT PRIVILEGES của V3 đã tự cấp quyền cho bảng mới do role chủ sở hữu tạo; cấp tường minh thêm để không phụ thuộc vào đó.
-- Đây KHÔNG phải bảng nhật ký chỉ-thêm: ứng dụng cần UPDATE (đánh dấu đã đọc) và DELETE (xóa thông báo, job dọn).
GRANT SELECT, INSERT, UPDATE, DELETE ON notifications TO ${app_role};
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO ${app_role};
