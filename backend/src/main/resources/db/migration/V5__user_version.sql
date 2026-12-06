-- Kstudy V5 (T4): khóa lạc quan cho bảng users.
--
-- Trước đây changePassword / updateProfile / resetPassword / setEnabled đọc cả dòng users vào entity rồi ghi đè cả dòng, nên một thao tác của admin
-- (vô hiệu hóa, đặt lại mật khẩu) chen vào giữa bị ĐẢO NGƯỢC khi lượt kia ghi sau. Cột version tăng mỗi lần dòng bị sửa bằng entity (Hibernate @Version)
-- và bằng câu UPDATE đổi mật khẩu có điều kiện; lượt ghi sau mà version đã đổi thì bị từ chối (409 UPDATE_CONFLICT) thay vì ghi đè.
-- Các UPDATE chỉ đụng bộ đếm đăng nhập (failed_attempts, locked_until) cố ý KHÔNG tăng version: chúng chỉ sửa đúng hai cột đó nên không làm hỏng thao tác nào.
ALTER TABLE users ADD COLUMN version BIGINT NOT NULL DEFAULT 0;
