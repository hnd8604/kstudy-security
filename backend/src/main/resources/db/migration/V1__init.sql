-- Kstudy: schema khởi tạo. Mọi thay đổi sau này viết thành file V2__..., V3__... (không sửa file này).

CREATE TABLE users (
    id                   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    username             VARCHAR(50)  NOT NULL UNIQUE,
    password_hash        VARCHAR(100) NOT NULL,              -- bcrypt, đã gồm salt
    role                 VARCHAR(20)  NOT NULL CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT')),
    full_name            VARCHAR(100) NOT NULL,
    student_code         VARCHAR(20) UNIQUE,
    email_enc            TEXT,                               -- AES-256-GCM
    email_lookup         VARCHAR(64) UNIQUE,                 -- HMAC-SHA256(email): tra cứu mà không cần giải mã
    phone_enc            TEXT,                               -- AES-256-GCM
    must_change_password BOOLEAN      NOT NULL DEFAULT FALSE,
    failed_attempts      INT          NOT NULL DEFAULT 0,
    locked_until         TIMESTAMPTZ,
    enabled              BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- Refresh token chỉ lưu dạng băm SHA-256: lộ database cũng không dùng lại được token
CREATE TABLE refresh_tokens (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id    BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_refresh_tokens_user ON refresh_tokens (user_id);

-- Device binding: khóa công khai EC P-256 sinh trong Android Keystore
CREATE TABLE devices (
    id          BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     BIGINT       NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    public_key  TEXT         NOT NULL,
    name        VARCHAR(100) NOT NULL,
    status      VARCHAR(20)  NOT NULL CHECK (status IN ('ACTIVE', 'PENDING', 'REVOKED')),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    approved_at TIMESTAMPTZ
);
-- Mỗi tài khoản chỉ có tối đa 1 thiết bị đang hoạt động
CREATE UNIQUE INDEX uq_devices_one_active ON devices (user_id) WHERE status = 'ACTIVE';

CREATE TABLE classes (
    id            BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    name          VARCHAR(100) NOT NULL,
    academic_year VARCHAR(20)  NOT NULL,
    room          VARCHAR(50),
    teacher_id    BIGINT       NOT NULL REFERENCES users (id),
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX idx_classes_teacher ON classes (teacher_id);

CREATE TABLE class_members (
    id         BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    class_id   BIGINT NOT NULL REFERENCES classes (id) ON DELETE CASCADE,
    student_id BIGINT NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    UNIQUE (class_id, student_id)
);
CREATE INDEX idx_class_members_student ON class_members (student_id);

CREATE TABLE attendance_sessions (
    id                 BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    class_id           BIGINT      NOT NULL REFERENCES classes (id) ON DELETE CASCADE,
    opened_by          BIGINT      NOT NULL REFERENCES users (id),
    opened_at          TIMESTAMPTZ NOT NULL,
    expires_at         TIMESTAMPTZ NOT NULL,
    late_after_minutes INT         NOT NULL,
    closed_at          TIMESTAMPTZ,
    require_location   BOOLEAN     NOT NULL,
    location_enc       TEXT,                                 -- AES-256-GCM, "lat,lng"
    radius_meters      INT         NOT NULL
);
-- Mỗi lớp chỉ có tối đa 1 phiên chưa đóng
CREATE UNIQUE INDEX uq_sessions_one_open ON attendance_sessions (class_id) WHERE closed_at IS NULL;

CREATE TABLE attendance_records (
    id              BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    session_id      BIGINT      NOT NULL REFERENCES attendance_sessions (id) ON DELETE CASCADE,
    student_id      BIGINT      NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    status          VARCHAR(20) NOT NULL CHECK (status IN ('PRESENT', 'LATE', 'ABSENT', 'EXCUSED')),
    method          VARCHAR(20) NOT NULL CHECK (method IN ('QR', 'PIN', 'MANUAL', 'AUTO')),
    checked_in_at   TIMESTAMPTZ,
    location_enc    TEXT,                                    -- AES-256-GCM
    distance_meters INT,
    device_id       BIGINT REFERENCES devices (id),
    updated_at      TIMESTAMPTZ NOT NULL,
    -- Mỗi sinh viên điểm danh tối đa 1 lần mỗi phiên (chống gửi lại yêu cầu)
    UNIQUE (session_id, student_id)
);
CREATE INDEX idx_records_student ON attendance_records (student_id);

-- Audit log: chỉ được thêm. Mỗi dòng chứa hash của dòng trước (hash chain) để phát hiện sửa đổi.
CREATE TABLE audit_logs (
    id             BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    actor_id       BIGINT,                                   -- không dùng FK: log phải còn kể cả khi xóa user
    actor_username VARCHAR(50),
    action         VARCHAR(50) NOT NULL,
    target_type    VARCHAR(50),
    target_id      BIGINT,
    details        TEXT        NOT NULL,
    ip             VARCHAR(45),
    created_at     TIMESTAMPTZ NOT NULL,
    prev_hash      VARCHAR(64) NOT NULL,
    hash           VARCHAR(64) NOT NULL
);

CREATE FUNCTION audit_logs_append_only() RETURNS trigger AS $$
BEGIN
    RAISE EXCEPTION 'audit_logs chỉ cho phép thêm, không cho sửa hoặc xóa';
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER trg_audit_logs_append_only
    BEFORE UPDATE OR DELETE ON audit_logs
    FOR EACH ROW EXECUTE FUNCTION audit_logs_append_only();
