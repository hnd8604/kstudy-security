package vn.edu.actvn.kstudy.api.attendance

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.classroom.ClassMember
import vn.edu.actvn.kstudy.api.classroom.ClassMemberRepository
import vn.edu.actvn.kstudy.api.classroom.CourseClass
import vn.edu.actvn.kstudy.api.classroom.CourseClassRepository
import vn.edu.actvn.kstudy.api.user.Role
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.util.Base64
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AttendanceSecurityTest : IntegrationTest() {
    @Autowired lateinit var classes: CourseClassRepository
    @Autowired lateinit var members: ClassMemberRepository

    // Toạ độ phòng học mẫu
    private val classLat = 21.0285110
    private val classLng = 105.8048170

    private var classId = 0L
    private lateinit var teacherToken: String
    private lateinit var studentToken: String
    private lateinit var studentKey: KeyPair

    @BeforeEach
    fun setUp() {
        val teacher = createUser("gv01", Role.TEACHER)
        createUser("gv02", Role.TEACHER)
        createUser("admin", Role.ADMIN)
        val student = createUser("sv01", Role.STUDENT, "AT1")
        val classmate = createUser("sv02", Role.STUDENT, "AT2")
        classId = classes.save(CourseClass("AT18A", "2026-2027", "301", teacher.id!!, clock.instant(), schedule = ALL_WEEK_SCHEDULE)).id!!
        members.saveAll(listOf(ClassMember(classId, student.id!!), ClassMember(classId, classmate.id!!)))

        teacherToken = login("gv01")
        studentToken = login("sv01")
        studentKey = newKeyPair()
        post("/api/devices", mapOf("publicKey" to publicKeyOf(studentKey), "name" to "Pixel 8"), studentToken)
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("ACTIVE"))
    }

    @Test
    fun `diem danh QR hop le thanh cong va khong the diem danh lan hai`() {
        val sessionId = openSession()
        val qr = currentQr(sessionId)

        checkIn(qr = qr).andExpect(status().isOk).andExpect(jsonPath("$.status").value("PRESENT"))
        checkIn(qr = qr).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ALREADY_CHECKED_IN"))
    }

    @Test
    fun `diem danh bang PIN va tinh di muon`() {
        val sessionId = openSession(lateAfterMinutes = 5)
        clock.advance(Duration.ofMinutes(6))
        val pin: String = json(get("/api/sessions/$sessionId/code", teacherToken), "$.pin")

        checkIn(pin = pin).andExpect(status().isOk).andExpect(jsonPath("$.status").value("LATE"))
    }

    @Test
    fun `QR chup lai gui cho ban o nha se het han sau khoang 30 giay`() {
        val sessionId = openSession()
        val qr = currentQr(sessionId)
        clock.advance(Duration.ofSeconds(45))

        checkIn(qr = qr).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("QR_EXPIRED"))
    }

    @Test
    fun `QR bi sua sessionId thi sai chu ky`() {
        val sessionId = openSession()
        val parts = currentQr(sessionId).split('.').toMutableList()
        parts[1] = (sessionId + 1).toString()

        checkIn(qr = parts.joinToString(".")).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_QR"))
    }

    @Test
    fun `yeu cau ky bang khoa cua may khac bi tu choi va duoc ghi log du transaction rollback`() {
        val sessionId = openSession()

        checkIn(qr = currentQr(sessionId), key = newKeyPair())
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("BAD_SIGNATURE"))
        assertThat(auditActions()).contains("CHECKIN_REJECTED")
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attendance_records", Long::class.java)).isZero()
    }

    @Test
    fun `X-Forwarded-For dai 100 ky tu khong lam mat audit CHECKIN_REJECTED, IP la thi ghi null`() {
        val sessionId = openSession()

        // remoteAddr là giá trị Tomcat đặt cho request (khi proxy được tin cậy, nó lấy từ X-Forwarded-For): 100 ký tự, dài hơn VARCHAR(45)
        val longIp = "x".repeat(100)
        checkIn(qr = currentQr(sessionId), key = newKeyPair(), remoteAddr = longIp, forwardedFor = longIp)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("BAD_SIGNATURE"))
        val ips = jdbc.queryForList("SELECT ip FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java)
        assertThat(ips).describedAs("dòng CHECKIN_REJECTED phải được ghi").hasSize(1)
        assertThat(ips.single()).isNull()

        // IP hợp lệ thì ghi đúng IP
        checkIn(qr = currentQr(sessionId), key = newKeyPair(), remoteAddr = "203.0.113.77")
            .andExpect(status().isForbidden)
        assertThat(jdbc.queryForList("SELECT ip FROM audit_logs WHERE action = 'CHECKIN_REJECTED' ORDER BY id", String::class.java))
            .containsExactly(null, "203.0.113.77")
    }

    @Test
    fun `gui lai yeu cau cu (replay) bi tu choi`() {
        val sessionId = openSession()
        val oldTimestamp = clock.millis() - Duration.ofMinutes(5).toMillis()

        checkIn(qr = currentQr(sessionId), timestamp = oldTimestamp)
            .andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("STALE_REQUEST"))
    }

    @Test
    fun `ngoai pham vi lop hoc hoac gia lap vi tri bi tu choi`() {
        val sessionId = openSession()

        // Cách khoảng 1,1 km về phía bắc
        checkIn(qr = currentQr(sessionId), lat = classLat + 0.01)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("OUT_OF_RANGE"))
        checkIn(qr = currentQr(sessionId), mockLocation = true)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MOCK_LOCATION"))
    }

    // Việc 2 (bước 9): từ chối theo vị trí PHẢI để lại dấu vết kiểm toán (luật CLAUDE.md: check-in bị từ chối phải gọi AuditService) và không ghi tọa độ thô vào audit
    @Test
    fun `ngoai geofence va isMock deu bi tu choi, ghi audit CHECKIN_REJECTED kem ly do va nguoi gui, khong ghi toa do tho, khong tao ban ghi diem danh`() {
        val sessionId = openSession()
        val studentId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'sv01'", Long::class.java)!!
        val outLat = classLat + 0.01

        checkIn(qr = currentQr(sessionId), lat = outLat).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("OUT_OF_RANGE"))
        checkIn(qr = currentQr(sessionId), mockLocation = true).andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("MOCK_LOCATION"))

        assertThat(jdbc.queryForList("SELECT details::jsonb ->> 'reason' FROM audit_logs WHERE action = 'CHECKIN_REJECTED' ORDER BY id", String::class.java))
            .describedAs("mỗi lần từ chối phải có đúng một dòng audit với lý do").containsExactly("OUT_OF_RANGE", "MOCK_LOCATION")
        assertThat(jdbc.queryForList("SELECT actor_id FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", Long::class.java)).containsOnly(studentId)
        val details = jdbc.queryForList("SELECT details::text FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java).joinToString()
        assertThat(details).describedAs("không ghi tọa độ thô vào audit").doesNotContain(classLat.toString().take(7), classLng.toString().take(7), outLat.toString().take(7))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attendance_records", Long::class.java)).describedAs("bị từ chối thì không có bản ghi điểm danh").isZero()
    }

    @Test
    fun `may bat Developer Options van diem danh duoc khi chua bat chan (mac dinh)`() {
        val sessionId = openSession()
        checkIn(qr = currentQr(sessionId), developerOptions = true).andExpect(status().isOk)
    }

    @Test
    fun `thiet bi root bi tu choi`() {
        val sessionId = openSession()
        checkIn(qr = currentQr(sessionId), rooted = true)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("COMPROMISED_DEVICE"))
    }

    @Test
    fun `giang vien khac khong xem duoc ma va khong mo phien cho lop khong phai cua minh (IDOR)`() {
        val sessionId = openSession()
        val otherTeacher = login("gv02")

        get("/api/sessions/$sessionId/code", otherTeacher).andExpect(status().isNotFound)
        get("/api/sessions/$sessionId/records", otherTeacher).andExpect(status().isNotFound)
        post("/api/classes/$classId/sessions", sessionBody(), otherTeacher).andExpect(status().isNotFound)
        // Sinh viên không gọi được API của giảng viên
        get("/api/sessions/$sessionId/code", studentToken).andExpect(status().isForbidden)
    }

    @Test
    fun `doi may phai cho admin duyet, truoc do may moi khong diem danh duoc`() {
        val sessionId = openSession()
        val newPhone = newKeyPair()
        val deviceId: Int = json(
            post("/api/devices", mapOf("publicKey" to publicKeyOf(newPhone), "name" to "Máy mới"), studentToken)
                .andExpect(jsonPath("$.status").value("PENDING")),
            "$.id",
        )
        checkIn(qr = currentQr(sessionId), key = newPhone).andExpect(status().isForbidden)

        post("/api/admin/devices/$deviceId/approve", token = login("admin")).andExpect(status().isOk)
        checkIn(qr = currentQr(sessionId), key = newPhone).andExpect(status().isOk)
        // Máy cũ đã bị thu hồi
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE status = 'REVOKED'", Long::class.java)).isEqualTo(1)
    }

    @Test
    fun `khoa thiet bi cua sv01 khong gan duoc cho sv02 (diem danh ho bang may minh)`() {
        val sessionId = openSession()
        val sv02Token = login("sv02")
        // sv02 chưa từng có thiết bị: trước bước 14 máy của sv01 sẽ tự ACTIVE cho sv02
        post("/api/devices", mapOf("publicKey" to publicKeyOf(studentKey), "name" to "Pixel 8"), sv02Token)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DEVICE_KEY_IN_USE"))
        checkIn(qr = currentQr(sessionId), token = sv02Token).andExpect(status().isForbidden)
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"))

        val sv02 = users.findByUsername("sv02")!!.id
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE user_id = ?", Long::class.java, sv02)).isZero()
        assertThat(jdbc.queryForList("SELECT actor_id FROM audit_logs WHERE action = 'DEVICE_KEY_REJECTED'", Long::class.java))
            .describedAs("lần từ chối phải có audit, ghi sau khi transaction đăng ký đã rollback").containsExactly(sv02)
        assertThat(jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'DEVICE_KEY_REJECTED'", String::class.java))
            .describedAs("không ghi khóa công khai vào audit").doesNotContain(publicKeyOf(studentKey).take(40))
    }

    @Test
    fun `cung khoa viet khac di (bo dau =) van bi coi la khoa cua tai khoan khac`() {
        val unpadded = publicKeyOf(studentKey).trimEnd('=')
        assertThat(unpadded).isNotEqualTo(publicKeyOf(studentKey))
        post("/api/devices", mapOf("publicKey" to unpadded, "name" to "Pixel 8"), login("sv02"))
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DEVICE_KEY_IN_USE"))
    }

    @Test
    fun `khoa cua thiet bi da thu hoi thi tai khoan khac dung lai duoc (doi chu may)`() {
        val deviceId = jdbc.queryForObject("SELECT id FROM devices WHERE status = 'ACTIVE'", Long::class.java)
        post("/api/admin/devices/$deviceId/revoke", token = login("admin")).andExpect(status().isOk)
        post("/api/devices", mapOf("publicKey" to publicKeyOf(studentKey), "name" to "Pixel 8"), login("sv02"))
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("ACTIVE"))
    }

    @Test
    fun `gui lai khoa dang cho duyet khong tao yeu cau moi`() {
        val newPhone = newKeyPair()
        val body = mapOf("publicKey" to publicKeyOf(newPhone), "name" to "Máy mới")
        val first: Int = json(post("/api/devices", body, studentToken).andExpect(status().isOk), "$.id")
        val second: Int = json(post("/api/devices", body, studentToken).andExpect(status().isOk), "$.id")
        assertThat(second).isEqualTo(first)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE status = 'PENDING'", Long::class.java)).isEqualTo(1)
    }

    @Test
    fun `cung tai khoan gui dang ky cung mot khoa dong thoi khong bi bao nham la cua tai khoan khac`() {
        val newPhone = newKeyPair()
        val body = mapOf("publicKey" to publicKeyOf(newPhone), "name" to "Máy mới")
        val threads = 6
        val pool = Executors.newFixedThreadPool(threads)
        val results = try {
            val start = CountDownLatch(1)
            val futures = List(threads) {
                pool.submit(Callable {
                    start.await()
                    post("/api/devices", body, studentToken).andReturn().response.let { it.status to it.contentAsString }
                })
            }
            start.countDown()
            futures.map { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertThat(results.map { it.first }).describedAs(results.toString()).containsOnly(200)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE status = 'PENDING'", Long::class.java)).isEqualTo(1)
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_logs WHERE action = 'DEVICE_KEY_REJECTED'", Long::class.java)).isZero()
    }

    @Test
    fun `dong phien tinh vang, sua thu cong co ghi log gia tri cu va moi`() {
        val sessionId = openSession()
        checkIn(qr = currentQr(sessionId)).andExpect(status().isOk)
        post("/api/sessions/$sessionId/close", token = teacherToken).andExpect(status().isOk)

        val records = get("/api/sessions/$sessionId/records", teacherToken)
        assertThat(json<List<String>>(records, "$[?(@.username == 'sv02')].status")).containsExactly("ABSENT")

        val sv02 = users.findByUsername("sv02")!!.id
        put("/api/sessions/$sessionId/records/$sv02", mapOf("status" to "EXCUSED", "reason" to "Có giấy khám bệnh"), teacherToken)
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("EXCUSED"))
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'ATTENDANCE_EDITED'", String::class.java)!!
        assertThat(details).contains("\"from\":\"ABSENT\"", "\"to\":\"EXCUSED\"", "giấy khám bệnh")
    }

    @Test
    fun `audit log khong sua duoc, va neu bi sua truc tiep thi chuoi hash phat hien`() {
        openSession()
        val admin = login("admin")
        get("/api/admin/audit-logs/verify", admin).andExpect(jsonPath("$.valid").value(true))

        // Trigger chặn UPDATE
        assertThatThrownBy { jdbc.update("UPDATE audit_logs SET details = '{}' WHERE id = 1") }
            .hasMessageContaining("chỉ cho phép thêm")

        // Kẻ tấn công có quyền cao nhất trong DB tắt trigger rồi sửa: chuỗi hash vẫn phát hiện ra
        jdbc.execute("ALTER TABLE audit_logs DISABLE TRIGGER trg_audit_logs_append_only")
        jdbc.update("UPDATE audit_logs SET actor_username = 'nguoi-khac' WHERE id = 2")
        jdbc.execute("ALTER TABLE audit_logs ENABLE TRIGGER trg_audit_logs_append_only")

        get("/api/admin/audit-logs/verify", admin)
            .andExpect(jsonPath("$.valid").value(false))
            .andExpect(jsonPath("$.firstBrokenId").value(2))
    }

    // ---- Bước 12, sửa lần 6 ----

    // W1: thu hồi máy ACTIVE xong thì máy đăng ký tiếp theo KHÔNG được tự ACTIVE (người biết mật khẩu điểm danh hộ được ngay sau khi bị thu hồi)
    @Test
    fun `W1 thu hoi may roi dang ky may moi thi may moi o PENDING va diem danh bang may do bi tu choi`() {
        val sessionId = openSession()
        val admin = login("admin")
        val oldDeviceId: Int = json(get("/api/devices/me", studentToken), "$[0].id")
        post("/api/admin/devices/$oldDeviceId/revoke", token = admin).andExpect(status().isOk)

        val newPhone = newKeyPair()
        val newDeviceId: Int = json(
            post("/api/devices", mapOf("publicKey" to publicKeyOf(newPhone), "name" to "Máy người khác"), studentToken)
                .andExpect(status().isOk).andExpect(jsonPath("$.status").value("PENDING")),
            "$.id",
        )
        checkIn(qr = currentQr(sessionId), key = newPhone)
            .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"))
        assertThat(jdbc.queryForObject("SELECT count(*) FROM devices WHERE status = 'ACTIVE'", Long::class.java)).isZero()

        // Admin duyệt thì mới điểm danh được
        post("/api/admin/devices/$newDeviceId/approve", token = admin).andExpect(status().isOk)
        checkIn(qr = currentQr(sessionId), key = newPhone).andExpect(status().isOk)
    }

    @Test
    fun `W1 nguoi dung chua tung co thiet bi thi may dau tien van tu dong ACTIVE`() {
        createUser("sv09", Role.STUDENT, "AT9")
        val token = login("sv09")
        post("/api/devices", mapOf("publicKey" to publicKeyOf(newKeyPair()), "name" to "Máy đầu"), token)
            .andExpect(status().isOk).andExpect(jsonPath("$.status").value("ACTIVE"))
    }

    // X6: thu hồi lần hai không ghi audit trùng
    @Test
    fun `X6 thu hoi thiet bi da bi thu hoi tra 409 va khong ghi audit lan nua`() {
        val admin = login("admin")
        val deviceId: Int = json(get("/api/devices/me", studentToken), "$[0].id")
        post("/api/admin/devices/$deviceId/revoke", token = admin).andExpect(status().isOk)
        assertThat(auditActions().count { it == "DEVICE_REVOKED" }).isEqualTo(1)

        post("/api/admin/devices/$deviceId/revoke", token = admin)
            .andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DEVICE_ALREADY_REVOKED"))
        assertThat(auditActions().count { it == "DEVICE_REVOKED" }).describedAs("không ghi audit trùng").isEqualTo(1)
    }

    // X3: MỌI check-in bị từ chối đều để lại dòng CHECKIN_REJECTED kèm mã lý do, và phản hồi giữ nguyên
    @Test
    fun `X3 PIN sai bi tu choi 400 va co dong audit CHECKIN_REJECTED voi ly do INVALID_PIN`() {
        openSession()
        checkIn(pin = "ZZZZZ9").andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("INVALID_PIN"))
        assertThat(rejectionReasons()).containsExactly("INVALID_PIN")
    }

    @Test
    fun `X3 sinh vien khong thuoc lop diem danh bang QR thi 404 va co dong audit CHECKIN_REJECTED`() {
        val sessionId = openSession()
        createUser("sv03", Role.STUDENT, "AT3")
        val outsiderToken = login("sv03")
        val outsiderKey = newKeyPair()
        post("/api/devices", mapOf("publicKey" to publicKeyOf(outsiderKey), "name" to "Máy ngoài lớp"), outsiderToken).andExpect(status().isOk)

        checkIn(qr = currentQr(sessionId), key = outsiderKey, token = outsiderToken)
            .andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("NOT_FOUND"))
        assertThat(rejectionReasons()).containsExactly("NOT_FOUND")
        val outsiderId = users.findByUsername("sv03")!!.id
        assertThat(jdbc.queryForList("SELECT actor_id FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", Long::class.java)).containsExactly(outsiderId)
    }

    @Test
    fun `X3 phien da dong, diem danh lan hai va thieu ca QR lan PIN deu ghi audit voi dung ly do, ma phan hoi khong doi`() {
        val sessionId = openSession()
        val qr = currentQr(sessionId)
        checkIn(qr = qr).andExpect(status().isOk)
        checkIn(qr = qr).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ALREADY_CHECKED_IN"))
        checkIn().andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("CODE_REQUIRED"))
        post("/api/sessions/$sessionId/close", token = teacherToken).andExpect(status().isOk)
        checkIn(qr = qr).andExpect(status().isBadRequest).andExpect(jsonPath("$.code").value("SESSION_CLOSED"))

        assertThat(rejectionReasons()).containsExactly("ALREADY_CHECKED_IN", "CODE_REQUIRED", "SESSION_CLOSED")
        // Không ghi tọa độ thô
        val details = jdbc.queryForList("SELECT details::text FROM audit_logs WHERE action = 'CHECKIN_REJECTED'", String::class.java).joinToString()
        assertThat(details).doesNotContain(classLat.toString().take(7), classLng.toString().take(7))
    }

    // W2: thông báo OUT_OF_RANGE không được lộ khoảng cách chính xác (tam giác hóa tọa độ lớp học bằng nhiều lần thử)
    @Test
    fun `W2 loi OUT_OF_RANGE khong lo so met chinh xac`() {
        val sessionId = openSession()
        val message: String = json(
            checkIn(qr = currentQr(sessionId), lat = classLat + 0.01)
                .andExpect(status().isForbidden).andExpect(jsonPath("$.code").value("OUT_OF_RANGE")),
            "$.message",
        )
        assertThat(message).describedAs("thông báo: $message").doesNotContainPattern("\\d")
    }

    // I2: hai check-in trùng đến cùng lúc → lượt sau vấp UNIQUE lúc ghi. Mô phỏng TẤT ĐỊNH bằng trigger chỉ có trong test: ngay trước khi dòng QR được chèn,
    // trigger chèn sẵn một dòng cùng (session, student) như thể lượt kia vừa commit. Trước đây: 409 CONFLICT chung chung và KHÔNG có audit.
    @Test
    fun `I2 check-in trung dong thoi vap UNIQUE thi tra 409 ALREADY_CHECKED_IN va co audit`() {
        val sessionId = openSession()
        try {
            jdbc.execute(
                "CREATE OR REPLACE FUNCTION test_dup_insert() RETURNS trigger AS \$\$ BEGIN " +
                    "INSERT INTO attendance_records (session_id, student_id, status, method, updated_at) VALUES (NEW.session_id, NEW.student_id, 'PRESENT', 'MANUAL', now()); " +
                    "RETURN NEW; END \$\$ LANGUAGE plpgsql"
            )
            jdbc.execute("CREATE TRIGGER trg_test_dup BEFORE INSERT ON attendance_records FOR EACH ROW WHEN (NEW.method = 'QR') EXECUTE FUNCTION test_dup_insert()")

            checkIn(qr = currentQr(sessionId)).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("ALREADY_CHECKED_IN"))
            assertThat(rejectionReasons()).containsExactly("ALREADY_CHECKED_IN")
        } finally {
            jdbc.execute("DROP TRIGGER IF EXISTS trg_test_dup ON attendance_records")
            jdbc.execute("DROP FUNCTION IF EXISTS test_dup_insert()")
        }
    }

    // I1: hai lượt thu hồi đồng thời trước đây cùng đọc ACTIVE (findById không khóa) → cả hai 200, hai dòng DEVICE_REVOKED. Nay đọc FOR UPDATE.
    @Test
    fun `I1 hai luot thu hoi dong thoi chi mot luot thanh cong va chi mot dong audit`() {
        val admin = login("admin")
        val deviceId: Int = json(get("/api/devices/me", studentToken), "$[0].id")
        repeat(5) { round ->
            if (round > 0) {
                // Đặt lại ACTIVE để lặp vài vòng (tăng khả năng hai lượt chồng nhau)
                jdbc.update("UPDATE devices SET status = 'ACTIVE' WHERE id = ?", deviceId.toLong())
            }
            val before = auditActions().count { it == "DEVICE_REVOKED" }
            val start = java.util.concurrent.CountDownLatch(1)
            val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
            try {
                val results = (1..2).map {
                    pool.submit<Int> {
                        start.await()
                        post("/api/admin/devices/$deviceId/revoke", token = admin).andReturn().response.status
                    }
                }
                start.countDown()
                val statuses = results.map { it.get(30, java.util.concurrent.TimeUnit.SECONDS) }.sorted()
                assertThat(statuses).describedAs("vòng $round").containsExactly(200, 409)
            } finally {
                pool.shutdownNow()
            }
            assertThat(auditActions().count { it == "DEVICE_REVOKED" } - before).describedAs("vòng $round: đúng một dòng audit").isEqualTo(1)
        }
    }

    private fun rejectionReasons(): List<String?> =
        jdbc.queryForList("SELECT details::jsonb ->> 'reason' FROM audit_logs WHERE action = 'CHECKIN_REJECTED' ORDER BY id", String::class.java)

    // ---- helpers ----

    private fun sessionBody(lateAfterMinutes: Int = 10) = mapOf(
        "durationMinutes" to 15, "lateAfterMinutes" to lateAfterMinutes, "requireLocation" to true,
        "latitude" to classLat, "longitude" to classLng, "radiusMeters" to 100,
    )

    private fun openSession(lateAfterMinutes: Int = 10): Long {
        val result = post("/api/classes/$classId/sessions", sessionBody(lateAfterMinutes), teacherToken).andExpect(status().isCreated)
        return json<Int>(result, "$.id").toLong()
    }

    private fun currentQr(sessionId: Long): String = json(get("/api/sessions/$sessionId/code", teacherToken), "$.qrToken")

    private fun checkIn(
        qr: String? = null,
        pin: String? = null,
        lat: Double = classLat + 0.0002, // cách khoảng 22 m
        lng: Double = classLng,
        mockLocation: Boolean = false,
        rooted: Boolean = false,
        developerOptions: Boolean? = null,
        timestamp: Long = clock.millis(),
        key: KeyPair = studentKey,
        remoteAddr: String? = null,
        forwardedFor: String? = null,
        token: String = studentToken,
    ): ResultActions {
        // Giống hệt cách app Android tạo nội dung cần ký (xem CheckInRequest.signedMessage)
        val message = listOf(
            "KSTUDY-CHECKIN-V1", qr.orEmpty(), pin?.uppercase().orEmpty(),
            String.format(Locale.ROOT, "%.7f", lat), String.format(Locale.ROOT, "%.7f", lng), timestamp.toString(),
        ).joinToString("\n")
        val body = mutableMapOf<String, Any>(
            "latitude" to lat, "longitude" to lng, "accuracyMeters" to 10.0,
            "mockLocation" to mockLocation, "rooted" to rooted, "emulator" to false,
            "timestamp" to timestamp, "signature" to sign(key, message),
        )
        developerOptions?.let { body["developerOptions"] = it }
        qr?.let { body["qrToken"] = it }
        pin?.let { body["pin"] = it }
        return if (remoteAddr == null) post("/api/attendance/check-in", body, token)
        else postFrom("/api/attendance/check-in", body, remoteAddr, forwardedFor, token)
    }

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun publicKeyOf(keyPair: KeyPair): String = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    private fun sign(keyPair: KeyPair, message: String): String =
        Base64.getEncoder().encodeToString(
            Signature.getInstance("SHA256withECDSA").run {
                initSign(keyPair.private)
                update(message.toByteArray())
                sign()
            }
        )
}
