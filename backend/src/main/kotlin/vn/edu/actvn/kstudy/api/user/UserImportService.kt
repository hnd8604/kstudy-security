package vn.edu.actvn.kstudy.api.user

import jakarta.annotation.PreDestroy
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.http.HttpStatus
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import vn.edu.actvn.kstudy.api.audit.AuditAction
import vn.edu.actvn.kstudy.api.audit.AuditService
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import vn.edu.actvn.kstudy.api.crypto.Randoms
import vn.edu.actvn.kstudy.api.user.dto.CreatedUserResponse
import vn.edu.actvn.kstudy.api.user.dto.ImportStudentRow
import vn.edu.actvn.kstudy.api.user.dto.ImportUsersRequest
import vn.edu.actvn.kstudy.api.user.dto.ImportUsersResponse
import vn.edu.actvn.kstudy.api.user.dto.UserResponse
import java.time.Clock
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.Semaphore
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

// Nhập hàng loạt sinh viên (POST /api/admin/users/import). TẤT CẢ HOẶC KHÔNG: một dòng trùng (username, mã sinh viên hoặc email; với DB hoặc trong chính tệp)
// thì 409 IMPORT_CONFLICT kèm `fields` dạng `students[3].username` và KHÔNG tạo tài khoản nào.
//
// Thứ tự: (1) kiểm số dòng, (2) kiểm lớp, (3) kiểm trùng bằng vài câu IN tham số hóa, (4) băm mật khẩu (bcrypt tốn CPU: làm NGOÀI transaction, song song),
// (5) MỘT transaction ghi hết (người dùng + thành viên lớp + audit). Hai admin import cùng lúc cùng một username: lượt sau vấp UNIQUE, transaction rollback sạch
// và ta kiểm trùng lại để trả đúng IMPORT_CONFLICT. Mật khẩu tạm chỉ có trong phản hồi (không ghi DB bản rõ, không ghi audit/log).
// Giới hạn tần suất riêng 3 lần/phút/admin ở UserRateLimitFilter. Thêm trần TOÀN SERVER: chỉ một lượt import chạy tại một thời điểm (Semaphore); lượt khác tới lúc đó
// nhận 503 IMPORT_BUSY + Retry-After, nên nhiều admin (hoặc một admin dùng nhiều token) không cộng dồn được 200 x bcrypt(12) lên CPU.
@Service
class UserImportService(
    private val users: UserRepository,
    private val classes: CourseClassRepository,
    private val members: ClassMemberRepository,
    private val passwordEncoder: PasswordEncoder,
    private val crypto: CryptoService,
    private val audit: AuditService,
    private val clock: Clock,
    private val props: AppProperties,
    txManager: PlatformTransactionManager,
) {
    private val tx = TransactionTemplate(txManager)

    // Số luồng bcrypt: tối đa 4 và không quá nửa số lõi, để các request khác vẫn có CPU
    val parallelism: Int = minOf(MAX_HASH_THREADS, maxOf(1, Runtime.getRuntime().availableProcessors() / 2))
    private val importPermits = Semaphore(1)
    private val threadCounter = AtomicInteger()
    private val hashPool = ThreadPoolExecutor(
        parallelism, parallelism, 30, TimeUnit.SECONDS, LinkedBlockingQueue(),
        ThreadFactory { r -> Thread(r, "import-bcrypt-${threadCounter.incrementAndGet()}").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    @PreDestroy
    fun shutdown() {
        hashPool.shutdownNow()
    }

    // Một dòng đã chuẩn hóa (email thường hóa + chỉ mục mù)
    // `code` = mã sinh viên đã chuẩn hóa chữ hoa: kiểm trùng (với DB và trong tệp) và lưu đều theo mã này, không phân biệt hoa/thường
    private class Row(val source: ImportStudentRow, val code: String, val email: String?, val emailLookup: String?)

    fun import(req: ImportUsersRequest): ImportUsersResponse {
        if (req.students.size > MAX_ROWS) {
            throw ApiException.badRequest("IMPORT_TOO_LARGE", "Mỗi lần nhập tối đa $MAX_ROWS dòng")
        }
        // Đang có một lượt import khác chạy: từ chối ngay (không xếp hàng, không giữ luồng Tomcat chờ)
        if (!importPermits.tryAcquire()) {
            throw ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IMPORT_BUSY", "Máy chủ đang xử lý một lượt nhập khác, vui lòng thử lại sau", retryAfterSeconds = BUSY_RETRY_AFTER_SECONDS)
        }
        try {
            return importLocked(req)
        } finally {
            importPermits.release()
        }
    }

    private fun importLocked(req: ImportUsersRequest): ImportUsersResponse {
        val classId = req.classId
        if (classId != null && classes.findByIdAndArchivedAtIsNull(classId) == null) throw ApiException.notFound("Không tìm thấy lớp học")

        val rows = req.students.map { s ->
            val email = s.email?.trim()?.lowercase()?.ifBlank { null }
            Row(s, s.studentCode.trim().uppercase(), email, email?.let(crypto::blindIndex))
        }
        findConflicts(rows).takeIf { it.isNotEmpty() }?.let(::conflict)

        // bcrypt song song trên executor riêng, ngoài transaction. Mật khẩu tạm do server sinh.
        val passwords = rows.map { Randoms.password() }
        val hashes = hashAll(passwords)

        val created = try {
            tx.execute { insertAll(rows, passwords, hashes, classId) }!!
        } catch (e: DataIntegrityViolationException) {
            // Đua với một lượt tạo tài khoản khác giữa bước kiểm trùng và bước ghi: transaction đã rollback hết. Kiểm lại để báo đúng dòng trùng.
            findConflicts(rows).takeIf { it.isNotEmpty() }?.let(::conflict)
            throw e
        }
        return ImportUsersResponse(created)
    }

    private fun hashAll(passwords: List<String>): List<String> {
        val futures = passwords.map { p -> CompletableFuture.supplyAsync({ passwordEncoder.encode(p)!! }, hashPool) }
        try {
            return futures.map { it.join() }
        } catch (e: CompletionException) {
            futures.forEach { it.cancel(true) }
            throw e.cause ?: e
        }
    }

    private fun insertAll(rows: List<Row>, passwords: List<String>, hashes: List<String>, classId: Long?): List<CreatedUserResponse> {
        // Khóa chia sẻ dòng lớp: lớp bị xóa mềm giữa chừng thì 404 và rollback toàn bộ
        if (classId != null) classes.findActiveForShare(classId) ?: throw ApiException.notFound("Không tìm thấy lớp học")
        val now = clock.instant()
        val saved = rows.mapIndexed { i, row ->
            val s = row.source
            users.save(
                User(s.username, hashes[i], Role.STUDENT, s.fullName.trim(), row.code).apply {
                    email = row.email
                    emailLookup = row.emailLookup
                    phone = s.phone?.ifBlank { null }
                    gender = s.gender
                    dateOfBirth = s.dateOfBirth
                    address = s.address?.trim()?.ifBlank { null }
                    major = s.major?.trim()?.ifBlank { null }
                    className = s.className?.trim()?.ifBlank { null }
                    mustChangePassword = true
                    createdAt = now
                    tempPasswordExpiresAt = now.plus(props.security.tempPasswordTtl)
                }
            )
        }
        if (classId != null) members.saveAll(saved.map { ClassMember(classId, it.id!!) })
        // Chỉ ghi số lượng và lớp: không ghi tên, mã sinh viên hay mật khẩu
        audit.log(AuditAction.USERS_IMPORTED, "USER", null, mapOf("count" to saved.size, "classId" to classId))
        return saved.mapIndexed { i, u -> CreatedUserResponse(UserResponse.forAdmin(u), passwords[i]) }
    }

    // Trùng với DB hoặc với dòng ĐẦU TIÊN trong tệp có cùng giá trị (các lần xuất hiện sau bị đánh dấu). Khóa kết quả: `students[i].field`.
    private fun findConflicts(rows: List<Row>): Map<String, String> {
        val fields = linkedMapOf<String, String>()
        val dbUsernames = users.findUsernamesIn(rows.map { it.source.username }).toSet()
        val dbCodes = users.findStudentCodesIn(rows.map { it.code }).toSet()
        val lookups = rows.mapNotNull { it.emailLookup }
        val dbEmails = if (lookups.isEmpty()) emptySet() else users.findEmailLookupsIn(lookups).toSet()
        val seenUsernames = hashSetOf<String>()
        val seenCodes = hashSetOf<String>()
        val seenEmails = hashSetOf<String>()
        rows.forEachIndexed { i, row ->
            if (row.source.username in dbUsernames) fields["students[$i].username"] = "Tên đăng nhập đã tồn tại"
            else if (!seenUsernames.add(row.source.username)) fields["students[$i].username"] = "Tên đăng nhập bị trùng trong tệp"
            if (row.code in dbCodes) fields["students[$i].studentCode"] = "Mã sinh viên đã tồn tại"
            else if (!seenCodes.add(row.code)) fields["students[$i].studentCode"] = "Mã sinh viên bị trùng trong tệp"
            row.emailLookup?.let {
                if (it in dbEmails) fields["students[$i].email"] = "Email đã được dùng cho tài khoản khác"
                else if (!seenEmails.add(it)) fields["students[$i].email"] = "Email bị trùng trong tệp"
            }
        }
        return fields
    }

    private fun conflict(fields: Map<String, String>): Nothing = throw ApiException(
        HttpStatus.CONFLICT, "IMPORT_CONFLICT", "Có dòng bị trùng, không tạo tài khoản nào", fields = fields,
    )

    companion object {
        const val MAX_ROWS = 200
        private const val MAX_HASH_THREADS = 4
        // bcrypt(12) x 200 dòng trên <= 4 luồng mất cỡ chục giây
        private const val BUSY_RETRY_AFTER_SECONDS = 10L
    }
}
