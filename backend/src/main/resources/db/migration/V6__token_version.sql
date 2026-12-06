-- Kstudy V6 (V7 trong bảng phát hiện): thu hồi access token ngay khi tài khoản đổi trạng thái.
--
-- Access token là JWT sống 15 phút, server không tra database để kiểm tra, nên trước đây token cũ còn dùng được tới ≤ 15 phút sau khi admin vô hiệu hóa tài khoản,
-- đặt lại mật khẩu, đổi vai trò, hoặc người dùng đổi mật khẩu (refresh token thì đã bị thu hồi ngay). Cột token_version tăng ở đúng các thao tác đó; access token mang
-- claim "tv" = giá trị lúc cấp, và mỗi request đã xác thực so claim với cột này (TokenRevocationService). Lệch thì 401 TOKEN_REVOKED.
--
-- KHÔNG dùng cột users.version (V5): nó tăng cả khi người dùng sửa hồ sơ (PUT /api/me), nên dùng nó sẽ đăng xuất oan người vừa đổi tên.
-- Các câu UPDATE đổi mật khẩu / đặt lại mật khẩu / bật tắt tài khoản trong UserRepository tự cộng token_version. Đổi vai trò hiện chưa có endpoint nào,
-- nên trigger dưới đây cộng token_version khi cột role đổi: mọi đường sửa vai trò sau này (kể cả sửa tay bằng SQL) đều thu hồi token, không phải nhớ gọi.
ALTER TABLE users ADD COLUMN token_version BIGINT NOT NULL DEFAULT 0;

CREATE FUNCTION users_bump_token_version_on_role_change() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    NEW.token_version := OLD.token_version + 1;
    RETURN NEW;
END
$$;

CREATE TRIGGER trg_users_role_token_version
    BEFORE UPDATE OF role ON users
    FOR EACH ROW
    WHEN (OLD.role IS DISTINCT FROM NEW.role)
    EXECUTE FUNCTION users_bump_token_version_on_role_change();
