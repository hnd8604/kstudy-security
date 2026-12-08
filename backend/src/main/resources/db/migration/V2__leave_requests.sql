-- Kstudy: đơn xin nghỉ có minh chứng. Không sửa V1__init.sql; thay đổi schema viết thành V3, V4...

CREATE TABLE leave_requests (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    class_id        BIGINT      NOT NULL REFERENCES classes (id) ON DELETE CASCADE,
    student_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    session_id      BIGINT      REFERENCES attendance_sessions (id) ON DELETE CASCADE,
    leave_date      DATE,
    reason_enc      TEXT        NOT NULL,                    -- AES-256-GCM: lý do nghỉ là dữ liệu cá nhân
    status          VARCHAR(20) NOT NULL CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED')),
    review_note_enc TEXT,                                    -- AES-256-GCM: ghi chú của giảng viên
    reviewed_by     BIGINT      REFERENCES users (id),
    reviewed_at     TIMESTAMPTZ,
    created_at      TIMESTAMPTZ NOT NULL,
    -- Mỗi đơn gắn với đúng một thứ: một phiên điểm danh HOẶC một ngày
    CONSTRAINT ck_leave_target CHECK ((session_id IS NOT NULL) <> (leave_date IS NOT NULL))
);
CREATE INDEX idx_leave_requests_student ON leave_requests (student_id, created_at DESC);
CREATE INDEX idx_leave_requests_class ON leave_requests (class_id, status, created_at DESC);

-- Mỗi sinh viên chỉ có tối đa 1 đơn đang chờ cho cùng một phiên (chặn cả khi hai request gửi cùng lúc)
CREATE UNIQUE INDEX uq_leave_one_pending_per_session ON leave_requests (student_id, session_id)
    WHERE status = 'PENDING' AND session_id IS NOT NULL;
-- Tương tự cho đơn gắn với một ngày
CREATE UNIQUE INDEX uq_leave_one_pending_per_date ON leave_requests (student_id, class_id, leave_date)
    WHERE status = 'PENDING' AND leave_date IS NOT NULL;

-- Metadata file minh chứng. Nội dung file nằm trên đĩa (app.storage.dir) dưới tên UUID ngẫu nhiên.
CREATE TABLE leave_request_attachments (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    leave_request_id BIGINT       NOT NULL REFERENCES leave_requests (id) ON DELETE CASCADE,
    stored_name      VARCHAR(64)  NOT NULL UNIQUE,           -- UUID do server sinh, không bao giờ lấy từ client
    original_name_enc TEXT        NOT NULL,                  -- tên gốc đã làm sạch, mã hóa (tên file có thể lộ chuyện sức khỏe)
    content_type     VARCHAR(30)  NOT NULL CHECK (content_type IN ('image/jpeg', 'image/png', 'application/pdf')),
    size_bytes       BIGINT       NOT NULL CHECK (size_bytes > 0),
    sha256           VARCHAR(64)  NOT NULL,                  -- băm SHA-256 của nội dung gốc (trước khi mã hóa)
    created_at       TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_leave_attachments_request ON leave_request_attachments (leave_request_id);
