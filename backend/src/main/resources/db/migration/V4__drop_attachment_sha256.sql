-- Bỏ cột sha256 của tệp minh chứng: băm bản rõ không ai dùng đến, nhưng lộ thông tin về nội dung tệp khi lộ bản sao lưu DB.
-- Tính toàn vẹn của tệp trên đĩa đã do thẻ xác thực AES-256-GCM lo (sửa một bit là giải mã thất bại).
ALTER TABLE leave_request_attachments DROP COLUMN sha256;
