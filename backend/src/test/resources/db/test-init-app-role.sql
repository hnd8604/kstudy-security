-- Tạo role ứng dụng (không phải superuser) cho Testcontainers, giống docker/db-init/01-app-role.sh của môi trường thật.
-- Migration V3 cần role này tồn tại. Các test thường vẫn kết nối bằng role chủ sở hữu của container;
-- AppRolePrivilegesTest kết nối bằng role này để kiểm tra quyền thật.
CREATE ROLE kstudy_app LOGIN PASSWORD 'kstudy_app_test' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION;
