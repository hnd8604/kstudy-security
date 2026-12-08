-- Kstudy V9 (bước 16): hạn dùng của mật khẩu tạm, mã sinh viên không phân biệt hoa/thường. Không sửa V1-V8.

-- ---- Mật khẩu tạm có hạn ----
-- Đặt = now + app.security.temp-password-ttl mỗi khi SERVER sinh mật khẩu tạm (tạo tài khoản, đặt lại, import); về NULL khi người dùng đổi mật khẩu.
-- NULL = không có hạn: mật khẩu do chính người dùng đặt, hoặc tài khoản tạo NGOÀI các đường sinh mật khẩu tạm của server (dữ liệu mẫu/seed). Bảng users đã có quyền cho role ứng dụng từ V3, cột mới nằm trong quyền cấp theo bảng.
ALTER TABLE users ADD COLUMN temp_password_expires_at TIMESTAMPTZ;

-- Tài khoản đang chờ đổi mật khẩu tạm lúc nâng cấp: tính hạn 72 giờ CỐ ĐỊNH từ lúc chạy migration (migration không đọc app.security.temp-password-ttl/APP_TEMP_PASSWORD_TTL;
-- trùng mặc định của cấu hình đó chỉ là trùng hợp). Muốn hạn khác thì admin đặt lại mật khẩu sau khi nâng cấp (hạn mới theo cấu hình).
UPDATE users SET temp_password_expires_at = now() + INTERVAL '72 hours' WHERE must_change_password = TRUE;

-- ---- Mã sinh viên ----
-- Bước 0: bảng ghi lại các mã bị gỡ ở bước 1, để admin biết cần nhập lại mã nào cho tài khoản nào (ban đầu thông tin này mất hẳn sau khi đặt NULL).
-- KHÔNG cấp quyền cho role ứng dụng (REVOKE bên dưới, vì ALTER DEFAULT PRIVILEGES của V3 tự cấp cho bảng mới): ứng dụng không đọc/ghi được, chỉ DBA đọc bằng quyền chủ sở hữu
-- (SELECT * FROM student_code_conflicts). Không khóa ngoại: bản ghi giữ nguyên dù tài khoản sau này bị xóa.
CREATE TABLE student_code_conflicts (
    user_id     BIGINT      NOT NULL,
    old_code    VARCHAR(20) NOT NULL,
    migrated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
REVOKE ALL ON student_code_conflicts FROM ${app_role};

-- Bước 1: dữ liệu cũ trùng khi bỏ phân biệt hoa/thường (vd 'at1801' và 'AT1801'): bản có id NHỎ NHẤT giữ mã, các bản còn lại bị đặt NULL
-- (admin nhập lại mã đúng cho các tài khoản này). Làm TRƯỚC khi đổi hoa để không vấp ràng buộc UNIQUE của V1.
INSERT INTO student_code_conflicts (user_id, old_code)
SELECT id, student_code FROM (
    SELECT id, student_code, row_number() OVER (PARTITION BY upper(student_code) ORDER BY id) AS rn
    FROM users WHERE student_code IS NOT NULL
) ranked
WHERE rn > 1;

UPDATE users SET student_code = NULL
WHERE id IN (
    SELECT id FROM (
        SELECT id, row_number() OVER (PARTITION BY upper(student_code) ORDER BY id) AS rn
        FROM users WHERE student_code IS NOT NULL
    ) ranked
    WHERE rn > 1
);

-- Bước 2: chuẩn hóa về chữ hoa. Mã chỉ gồm A-Z, a-z, 0-9 (API kiểm), nên upper() không phụ thuộc locale.
UPDATE users SET student_code = upper(student_code) WHERE student_code IS NOT NULL AND student_code <> upper(student_code);

-- Bước 3: chỉ mục duy nhất không phân biệt hoa/thường (NULL không bị tính trùng). Chặn cả đường ghi quên chuẩn hóa và hai yêu cầu đua nhau.
CREATE UNIQUE INDEX uq_users_student_code_upper ON users (upper(student_code));
