package vn.edu.actvn.kstudy.api.user

import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.query.Param
import java.time.Instant

// Spring Data JPA luôn dùng truy vấn tham số hóa (PreparedStatement): giá trị người dùng nhập
// không bao giờ được ghép vào chuỗi SQL, nên không bị SQL Injection.
interface UserRepository : JpaRepository<User, Long> {
    // Trạng thái dùng để kiểm tra thu hồi access token theo từng request (V7): chỉ hai cột, không nạp entity (không giải mã email/điện thoại)
    interface AuthState {
        val tokenVersion: Long
        val enabled: Boolean
    }

    @Query("select u.tokenVersion as tokenVersion, u.enabled as enabled from User u where u.id = :id")
    fun findAuthState(@Param("id") id: Long): AuthState?

    fun findByUsername(username: String): User?
    fun existsByUsername(username: String): Boolean
    fun existsByStudentCode(studentCode: String): Boolean
    fun findByEmailLookup(emailLookup: String): User?
    fun findByStudentCode(studentCode: String): User?

    // Projection NHẸ (không nạp entity): chỉ các cột cần hiển thị, nên KHÔNG giải mã email/điện thoại/ngày sinh/địa chỉ (AES-GCM) của hàng trăm người cho mỗi trang danh sách.
    // Dùng cho danh sách sinh viên/tên giảng viên của overview và dữ liệu điểm danh theo lớp.
    @Query("select new vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary(u.id, u.username, u.fullName, u.studentCode) from User u where u.id in :ids")
    fun findSummariesByIds(@Param("ids") ids: Collection<Long>): List<vn.edu.actvn.kstudy.api.classroom.dto.StudentSummary>

    // Thống kê admin: chỉ tài khoản đang bật
    fun countByRoleAndEnabledTrue(role: Role): Long

    // Kiểm tra trùng hàng loạt cho import (tham số hóa; mỗi câu một IN-list ≤ 200 phần tử)
    @Query("select u.username from User u where u.username in :names")
    fun findUsernamesIn(@Param("names") names: Collection<String>): List<String>

    @Query("select u.studentCode from User u where u.studentCode in :codes")
    fun findStudentCodesIn(@Param("codes") codes: Collection<String>): List<String>

    @Query("select u.emailLookup from User u where u.emailLookup in :lookups")
    fun findEmailLookupsIn(@Param("lookups") lookups: Collection<String>): List<String>

    // Hai câu lệnh dưới đây là cách DUY NHẤT tăng bộ đếm đăng nhập sai (R4). Mỗi câu là một UPDATE nguyên tử trong Postgres:
    // UPDATE khóa dòng người dùng tới hết transaction, lượt sai đến cùng lúc phải chờ rồi đọc lại giá trị mới nhất,
    // nên không còn kiểu "đọc 0, cùng ghi 1" làm tài khoản không bao giờ chạm ngưỡng. Chỉ dùng tham số, không nối chuỗi.
    // Tăng bộ đếm nếu tài khoản KHÔNG đang bị khóa. Trả về giá trị mới, hoặc null nếu tài khoản đang khóa (không tăng, không gia hạn khóa).
    @Query(
        """
        UPDATE users SET failed_attempts = failed_attempts + 1
        WHERE id = :id AND (locked_until IS NULL OR locked_until <= :now)
        RETURNING failed_attempts
        """,
        nativeQuery = true,
    )
    fun incrementFailedAttempts(@Param("id") id: Long, @Param("now") now: Instant): Int?

    // Khóa tài khoản và đặt lại bộ đếm nếu đã đạt ngưỡng và chưa bị khóa. Trả về id nếu LƯỢT NÀY là lượt đã khóa, null nếu không.
    @Query(
        """
        UPDATE users SET locked_until = :until, failed_attempts = 0
        WHERE id = :id AND failed_attempts >= :max AND (locked_until IS NULL OR locked_until <= :now)
        RETURNING id
        """,
        nativeQuery = true,
    )
    fun lockIfThresholdReached(
        @Param("id") id: Long,
        @Param("max") max: Int,
        @Param("now") now: Instant,
        @Param("until") until: Instant,
    ): Long?

    // Đăng nhập ĐÚNG: đặt lại bộ đếm sai và mở khóa, chỉ đụng đúng hai cột này (S4, KHÔNG ghi cả entity). Có điều kiện: dòng vẫn còn enabled, vẫn
    // đúng password_hash đã xác thực bằng bcrypt và chưa bị khóa. Admin vừa đặt lại mật khẩu/vô hiệu hóa trong lúc bcrypt chạy thì điều kiện sai,
    // trả null và đăng nhập bị từ chối thay vì cấp token cho trạng thái cũ.
    @Query(
        """
        UPDATE users SET failed_attempts = 0, locked_until = NULL
        WHERE id = :id AND enabled = TRUE AND password_hash = :hash AND (locked_until IS NULL OR locked_until <= :now)
        RETURNING id
        """,
        nativeQuery = true,
    )
    fun resetLoginStateIfUnchanged(@Param("id") id: Long, @Param("hash") hash: String, @Param("now") now: Instant): Long?

    // V7: ba câu UPDATE đổi mật khẩu / đặt lại mật khẩu / bật-tắt tài khoản dưới đây còn cộng token_version, làm mọi access token đã cấp trước đó bị từ chối (TokenRevocationService).
    // Đổi vai trò do trigger trg_users_role_token_version (V6) lo. Đăng nhập, bộ đếm sai/khóa và sửa hồ sơ cố ý KHÔNG đụng cột này.
    // Đổi mật khẩu (T4): chỉ ghi nếu dòng vẫn đúng phiên bản đã đọc (chưa ai đổi mật khẩu/hồ sơ/vai trò/trạng thái), tài khoản còn bật và KHÔNG đang bị khóa
    // (N1: bộ đếm sai/khóa không tăng version, nên thiếu điều kiện này thì loạt yêu cầu đồng thời đọc user trước lúc bị khóa vẫn đổi được mật khẩu sau khi đã khóa).
    // Đổi thành công thì xóa bộ đếm sai (N2). Trả id nếu lượt này đã ghi, null nếu không (người gọi phân biệt khóa/xung đột).
    // Tăng version như một lần sửa entity, nên một lượt sửa bằng entity đang chạy dở sẽ gặp xung đột thay vì ghi đè.
    @Query(
        """
        UPDATE users SET password_hash = :hash, must_change_password = FALSE, temp_password_expires_at = NULL, failed_attempts = 0, version = version + 1, token_version = token_version + 1
        WHERE id = :id AND version = :version AND enabled = TRUE
          AND (locked_until IS NULL OR locked_until <= :now)
        RETURNING id
        """,
        nativeQuery = true,
    )
    fun changePasswordIfUnchanged(
        @Param("id") id: Long,
        @Param("version") version: Long,
        @Param("hash") hash: String,
        @Param("now") now: Instant,
    ): Long?

    // Thao tác của ADMIN (U5): KHÔNG kiểm version (một sinh viên spam PUT /api/me tăng version liên tục không được làm admin nhận 409) nhưng vẫn TĂNG version,
    // nên lượt ghi bằng entity đang chạy dở của người dùng vẫn gặp xung đột và không đảo ngược thao tác của admin (T4). Là một UPDATE nguyên tử theo id: nó khóa dòng
    // tới hết transaction, lượt khác chờ rồi đọc lại. Mọi cột liên quan được gán TƯỜNG MINH (failed_attempts, locked_until): nếu để @DynamicUpdate quyết định thì
    // cột không đổi so với bản đã đọc không được ghi, và tài khoản bị khóa/tăng bộ đếm SAU lúc admin đọc vẫn còn khóa sau khi admin "đặt lại".
    @Query(
        """
        UPDATE users SET password_hash = :hash, must_change_password = TRUE, temp_password_expires_at = :expires, failed_attempts = 0, locked_until = NULL, version = version + 1, token_version = token_version + 1
        WHERE id = :id
        RETURNING id
        """,
        nativeQuery = true,
    )
    fun resetPasswordByAdmin(@Param("id") id: Long, @Param("hash") hash: String, @Param("expires") expires: Instant): Long?

    @Query(
        """
        UPDATE users SET enabled = :enabled, version = version + 1, token_version = token_version + 1
        WHERE id = :id
        RETURNING id
        """,
        nativeQuery = true,
    )
    fun setEnabledByAdmin(@Param("id") id: Long, @Param("enabled") enabled: Boolean): Long?

    // Tìm người dùng (F1). KHÔNG dùng kiểu `(:q is null or ... like concat('%', :q, '%'))`: khi q = null Hibernate gửi tham số không có kiểu (bytea) cho
    // PostgreSQL và lỗi "function lower(bytea) does not exist" (GET /api/admin/users không có q trả 500). Thay vào đó mỗi tổ hợp (có/không có role, có/không có q)
    // là một câu JPQL riêng, không có tham số null nào; UserService chọn câu phù hợp. Vẫn chỉ dùng tham số, không nối chuỗi.
    // Hai câu searchBy* dùng `escape '\'` (X5): tham số q phải được UserService.escapeLike() thoát `\`, `%`, `_` trước, để chúng là ký tự thường chứ không phải ký tự đại diện.
    @Query("select u from User u order by u.role, u.username")
    fun listAll(): List<User>

    @Query("select u from User u where u.role = :role order by u.role, u.username")
    fun listByRole(@Param("role") role: Role): List<User>

    @Query(
        """
        select u from User u
        where lower(u.username) like lower(concat('%', :q, '%')) escape '\'
           or lower(u.fullName) like lower(concat('%', :q, '%')) escape '\'
        order by u.role, u.username
        """
    )
    fun searchByText(@Param("q") q: String): List<User>

    @Query(
        """
        select u from User u
        where u.role = :role
          and (lower(u.username) like lower(concat('%', :q, '%')) escape '\'
               or lower(u.fullName) like lower(concat('%', :q, '%')) escape '\')
        order by u.role, u.username
        """
    )
    fun searchByRoleAndText(@Param("role") role: Role, @Param("q") q: String): List<User>
}
