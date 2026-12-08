-- Kstudy V7 (bước 14): một khóa thiết bị (một máy cài app) chỉ gắn với MỘT tài khoản.
--
-- Trước đây chỉ có "mỗi tài khoản tối đa 1 thiết bị ACTIVE" (uq_devices_one_active), không có chiều ngược lại: sinh viên A đăng nhập tài khoản của B trên máy
-- của A, B chưa từng có thiết bị nên máy A tự ACTIVE cho B, và A điểm danh hộ B bằng chính máy mình. DeviceService từ chối khóa đang được tài khoản khác dùng
-- (409 DEVICE_KEY_IN_USE); chỉ mục dưới đây là lưới đỡ khi hai tài khoản đăng ký cùng khóa đồng thời. Thiết bị REVOKED không giữ khóa (đổi chủ máy).

-- Dữ liệu cũ có thể đã trùng khóa: mỗi khóa giữ MỘT thiết bị, ưu tiên máy đang ACTIVE (đang dùng được), rồi tới bản tạo sớm nhất;
-- các bản trùng còn lại bị thu hồi (chỉ ảnh hưởng máy dùng chung cho nhiều tài khoản, đúng ca cần chặn).
UPDATE devices d
SET status = 'REVOKED'
FROM (SELECT id,
             ROW_NUMBER() OVER (PARTITION BY public_key ORDER BY (status = 'ACTIVE') DESC, id) AS rn
      FROM devices
      WHERE status <> 'REVOKED') ranked
WHERE d.id = ranked.id
  AND ranked.rn > 1;

CREATE UNIQUE INDEX uq_devices_key_in_use ON devices (public_key) WHERE status <> 'REVOKED';
