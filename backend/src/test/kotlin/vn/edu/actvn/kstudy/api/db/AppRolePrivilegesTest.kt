package vn.edu.actvn.kstudy.api.db

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Test
import vn.edu.actvn.kstudy.api.IntegrationTest
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

// M4: ứng dụng chạy bằng role Postgres KHÔNG phải superuser (V3__app_role_grants.sql).
// Test kết nối thẳng bằng role kstudy_app (do test-init-app-role.sql tạo, giống docker/db-init/01-app-role.sh) và kiểm tra quyền thật.
// Các test khác vẫn dùng role chủ sở hữu của container.
class AppRolePrivilegesTest : IntegrationTest() {

    private fun <T> asAppRole(block: (Connection) -> T): T {
        val url = jdbc.dataSource!!.connection.use { it.metaData.url }
        return DriverManager.getConnection(url, "kstudy_app", "kstudy_app_test").use(block)
    }

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.query(sql: String): String = createStatement().use { st -> st.executeQuery(sql).use { rs -> rs.next(); rs.getString(1) } }

    // 42501 = insufficient_privilege
    private fun assertDenied(connection: Connection, sql: String) {
        assertThatThrownBy { connection.exec(sql) }
            .describedAs(sql)
            .isInstanceOfSatisfying(SQLException::class.java) { assertThat(it.sqlState).describedAs("$sql -> ${it.message}").isEqualTo("42501") }
    }

    private val insertAudit =
        "INSERT INTO audit_logs (action, details, created_at, prev_hash, hash) VALUES ('TEST', '{}', now(), '${"0".repeat(64)}', '${"1".repeat(64)}')"

    @Test
    fun `role ung dung khong phai superuser, khong so huu bang`() {
        asAppRole { c ->
            assertThat(c.query("SELECT current_user")).isEqualTo("kstudy_app")
            assertThat(c.query("SELECT rolsuper::text FROM pg_roles WHERE rolname = current_user")).isEqualTo("false")
            assertThat(c.query("SELECT rolcreaterole::text FROM pg_roles WHERE rolname = current_user")).isEqualTo("false")
            assertThat(c.query("SELECT rolcreatedb::text FROM pg_roles WHERE rolname = current_user")).isEqualTo("false")
            assertThat(c.query("SELECT tableowner = current_user FROM pg_tables WHERE tablename = 'audit_logs'")).isEqualTo("f")
        }
    }

    @Test
    fun `audit_logs chi duoc SELECT va INSERT, khong UPDATE DELETE TRUNCATE, khong tat duoc trigger`() {
        asAppRole { c ->
            c.exec(insertAudit)
            assertThat(c.query("SELECT count(*) FROM audit_logs")).isEqualTo("1")

            assertDenied(c, "UPDATE audit_logs SET details = '{}' WHERE false")  // cấm cả khi không khớp dòng nào: bị chặn từ khâu cấp quyền
            assertDenied(c, "DELETE FROM audit_logs WHERE false")
            assertDenied(c, "TRUNCATE audit_logs")
            // Kẻ có mật khẩu DB của ứng dụng không tắt được trigger chống sửa, không xóa được bảng hay thay hàm trigger
            assertDenied(c, "ALTER TABLE audit_logs DISABLE TRIGGER trg_audit_logs_append_only")
            assertDenied(c, "DROP TRIGGER trg_audit_logs_append_only ON audit_logs")
            assertDenied(c, "DROP TABLE audit_logs")
            assertDenied(c, "ALTER TABLE audit_logs DROP COLUMN hash")
            assertDenied(c, "CREATE OR REPLACE FUNCTION audit_logs_append_only() RETURNS trigger AS 'BEGIN RETURN NEW; END;' LANGUAGE plpgsql")
        }
        // Dòng vừa chèn vẫn còn nguyên (đọc bằng role chủ sở hữu)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'TEST'", Long::class.java)).isEqualTo(1)
    }

    @Test
    fun `bang nghiep vu doc ghi duoc nhung khong doi duoc cau truc, khong dung duoc lich su migration`() {
        asAppRole { c ->
            c.exec("SELECT count(*) FROM users")
            c.exec("UPDATE users SET enabled = enabled WHERE false")
            c.exec("DELETE FROM leave_requests WHERE false")
            c.exec("UPDATE attendance_records SET status = status WHERE false")

            assertDenied(c, "DROP TABLE users")
            assertDenied(c, "ALTER TABLE users ADD COLUMN x int")
            assertDenied(c, "TRUNCATE users CASCADE")
            // CREATE TABLE trong schema public bị cấm ở đây chủ yếu nhờ mặc định của PostgreSQL 15+, KHÔNG chứng minh được V3:
            // xem test "V3 thu hoi quyen CREATE tren schema public cua PUBLIC..." bên dưới (mô phỏng PG < 15 rồi chạy lại đúng câu REVOKE của V3).
            assertDenied(c, "SELECT * FROM flyway_schema_history")
            assertDenied(c, "CREATE ROLE ke_tan_cong SUPERUSER")
        }
    }

    // V8 (bước 15): bảng notifications mới phải dùng được bằng role ứng dụng (đọc, thêm, đánh dấu đã đọc, xóa) nhưng không đổi được cấu trúc
    @Test
    fun `bang notifications cua V8 duoc cap quyen doc ghi cho role ung dung, khong doi duoc cau truc`() {
        jdbc.update("INSERT INTO users (username, password_hash, role, full_name) VALUES ('tv-notif', 'x', 'STUDENT', 'TV')")
        val userId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'tv-notif'", Long::class.java)!!
        asAppRole { c ->
            c.exec("INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at) VALUES ($userId, 'ABSENCE', 't', 'b', 'k1', now())")
            c.exec("INSERT INTO notifications (user_id, type, title, body, dedup_key, created_at) VALUES ($userId, 'ABSENCE', 't', 'b', 'k1', now()) ON CONFLICT (user_id, dedup_key) DO NOTHING")
            assertThat(c.query("SELECT count(*) FROM notifications")).isEqualTo("1")
            c.exec("UPDATE notifications SET read_at = now() WHERE user_id = $userId")
            c.exec("DELETE FROM notifications WHERE user_id = $userId")
            assertDenied(c, "DROP TABLE notifications")
            assertDenied(c, "ALTER TABLE notifications ADD COLUMN x int")
            assertDenied(c, "TRUNCATE notifications")
        }
    }

    // V9 (bước 16): student_code_conflicts chỉ cho DBA đọc; role ứng dụng không đọc/ghi/xóa được dù ALTER DEFAULT PRIVILEGES của V3 tự cấp quyền cho bảng mới
    @Test
    fun `bang student_code_conflicts cua V9 khong cap quyen nao cho role ung dung`() {
        asAppRole { c ->
            assertDenied(c, "SELECT * FROM student_code_conflicts")
            assertDenied(c, "INSERT INTO student_code_conflicts (user_id, old_code) VALUES (1, 'x')")
            assertDenied(c, "DELETE FROM student_code_conflicts")
        }
    }

    @Test
    fun `bang tao sau nay do role chu so huu tao cung tu dong duoc cap quyen doc ghi (ALTER DEFAULT PRIVILEGES)`() {
        jdbc.execute("CREATE TABLE tmp_future_table (id int GENERATED ALWAYS AS IDENTITY PRIMARY KEY, v text)")
        try {
            asAppRole { c ->
                c.exec("INSERT INTO tmp_future_table (v) VALUES ('a')")
                c.exec("UPDATE tmp_future_table SET v = 'b'")
                assertThat(c.query("SELECT v FROM tmp_future_table")).isEqualTo("b")
                c.exec("DELETE FROM tmp_future_table")
                assertDenied(c, "DROP TABLE tmp_future_table")
            }
        } finally {
            jdbc.execute("DROP TABLE tmp_future_table")
        }
    }

    // Từ PostgreSQL 15 trở đi PUBLIC không còn CREATE trên schema public theo mặc định, nên test "CREATE TABLE bị cấm" ở trên luôn xanh
    // dù V3 có làm gì hay không. Test này chứng minh chính V3: dựng lại trạng thái cũ của PG < 15 (PUBLIC có CREATE) cho thấy role ứng dụng
    // TẠO được bảng (nghĩa là kiểm tra này nhạy), rồi chạy ĐÚNG câu REVOKE đọc từ file V3 thật và kiểm tra role ứng dụng bị cấm lại.
    @Test
    fun `V3 thu hoi quyen CREATE tren schema public cua PUBLIC, mo phong PG cu roi chay lai dung cau REVOKE cua V3`() {
        val v3 = javaClass.getResourceAsStream("/db/migration/V3__app_role_grants.sql")!!.use { String(it.readAllBytes(), Charsets.UTF_8) }
        val revoke = v3.lines().map { it.trim() }.singleOrNull { it.startsWith("REVOKE CREATE ON SCHEMA public FROM PUBLIC") }
        assertThat(revoke).describedAs("V3 phải có câu REVOKE CREATE ON SCHEMA public FROM PUBLIC").isNotNull()

        fun appCanCreate() = asAppRole { it.query("SELECT has_schema_privilege('kstudy_app', 'public', 'CREATE')") } == "t"
        fun publicHasCreate() = jdbc.queryForObject(
            "SELECT count(*) FROM pg_namespace n, aclexplode(n.nspacl) a WHERE n.nspname = 'public' AND a.grantee = 0 AND a.privilege_type = 'CREATE'",
            Long::class.java,
        ) == 1L

        // Trạng thái sau V3 (đã chạy trên container thử): PUBLIC không có CREATE, role ứng dụng không tạo được gì
        assertThat(publicHasCreate()).describedAs("sau V3, PUBLIC không có CREATE trên schema public").isFalse()
        assertThat(appCanCreate()).isFalse()
        try {
            // Mô phỏng PG < 15: PUBLIC có CREATE. Role ứng dụng (thành viên PUBLIC) giờ tạo được bảng trong public.
            jdbc.execute("GRANT CREATE ON SCHEMA public TO PUBLIC")
            assertThat(publicHasCreate()).isTrue()
            assertThat(appCanCreate()).describedAs("khi PUBLIC có CREATE thì role ứng dụng tạo được bảng").isTrue()
            asAppRole { c ->
                c.exec("CREATE TABLE public.tmp_ke_tan_cong (id int)")
                c.exec("DROP TABLE public.tmp_ke_tan_cong")
            }

            // Chạy đúng câu REVOKE của V3: quyền bị thu hồi, role ứng dụng bị cấm lại
            jdbc.execute(revoke!!)
            assertThat(publicHasCreate()).isFalse()
            assertThat(appCanCreate()).isFalse()
            asAppRole { c -> assertDenied(c, "CREATE TABLE public.tmp_ke_tan_cong (id int)") }
        } finally {
            jdbc.execute(revoke!!) // trả schema về đúng trạng thái sau V3 cho các test khác
        }
        // V3 vẫn cho role ứng dụng dùng schema (USAGE) để đọc/ghi bảng nghiệp vụ
        asAppRole { c -> assertThat(c.query("SELECT has_schema_privilege('kstudy_app', 'public', 'USAGE')")).isEqualTo("t") }
    }
}
