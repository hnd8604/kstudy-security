package vn.edu.actvn.kstudy.api.device

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import vn.edu.actvn.kstudy.api.IntegrationTest
import vn.edu.actvn.kstudy.api.user.Role
import java.time.Duration

// Bước 16: màn admin duyệt thiết bị. Mọi phản hồi /api/admin/devices/* là AdminDeviceResponse (có username, fullName, studentCode, approvedAt, KHÔNG có khóa công khai);
// GET /api/admin/users/{id}/devices liệt kê mọi máy của một tài khoản. Chỉ ADMIN.
class AdminDeviceTest : IntegrationTest() {
    @Autowired lateinit var devices: DeviceRepository

    private lateinit var admin: String
    private lateinit var student: String
    private lateinit var teacher: String
    private var studentId = 0L
    private var otherId = 0L

    @BeforeEach
    fun setUp() {
        createUser("admin", Role.ADMIN)
        createUser("gv01", Role.TEACHER)
        studentId = createUser("sv01", Role.STUDENT, "AT1801").id!!
        otherId = createUser("sv02", Role.STUDENT, "AT1802").id!!
        admin = login("admin"); teacher = login("gv01"); student = login("sv01")
    }

    private fun device(userId: Long, key: String, status: DeviceStatus, name: String = "Điện thoại số ${status.name}-$userId"): Long {
        clock.advance(Duration.ofMinutes(1)) // createdAt khác nhau để kiểm thứ tự
        return devices.save(Device(userId, key, name, status, clock.instant()).apply { if (status == DeviceStatus.ACTIVE) approvedAt = clock.instant() }).id!!
    }

    @Test
    fun `pending tra username, hoTen, maSinhVien cua chu may, approvedAt null va khong lo khoa cong khai`() {
        val id = device(studentId, "KEY-PENDING-1", DeviceStatus.PENDING, "Điện thoại của An")
        val body = get("/api/admin/devices/pending", admin).andExpect(status().isOk)
            .andExpect(jsonPath("$[0].id").value(id)).andExpect(jsonPath("$[0].userId").value(studentId))
            .andExpect(jsonPath("$[0].username").value("sv01")).andExpect(jsonPath("$[0].fullName").value("Người dùng sv01"))
            .andExpect(jsonPath("$[0].studentCode").value("AT1801")).andExpect(jsonPath("$[0].status").value("PENDING"))
            .andExpect(jsonPath("$[0].name").value("Điện thoại của An")).andExpect(jsonPath("$[0].approvedAt").doesNotExist())
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(body).doesNotContain("KEY-PENDING-1").doesNotContain("publicKey")
    }

    @Test
    fun `duyet may moi khi da co may ACTIVE - may cu bi thu hoi, may moi ACTIVE co approvedAt, audit ghi revokedDeviceId, phan hoi co username`() {
        val old = device(studentId, "KEY-OLD", DeviceStatus.ACTIVE)
        val fresh = device(studentId, "KEY-NEW", DeviceStatus.PENDING)
        post("/api/admin/devices/$fresh/approve", token = admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("ACTIVE")).andExpect(jsonPath("$.username").value("sv01")).andExpect(jsonPath("$.studentCode").value("AT1801"))
            .andExpect(jsonPath("$.approvedAt").value(clock.instant().toString()))
        assertThat(devices.findById(old).get().status).isEqualTo(DeviceStatus.REVOKED)
        assertThat(devices.findAllByUserIdAndStatus(studentId, DeviceStatus.ACTIVE)).hasSize(1)
        val details = jdbc.queryForObject("SELECT details FROM audit_logs WHERE action = 'DEVICE_APPROVED'", String::class.java)!!
        assertThat(details).contains("\"revokedDeviceId\":$old")
    }

    @Test
    fun `thu hoi tra AdminDeviceResponse co username`() {
        val id = device(studentId, "KEY-A", DeviceStatus.ACTIVE)
        post("/api/admin/devices/$id/revoke", token = admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("REVOKED")).andExpect(jsonPath("$.username").value("sv01")).andExpect(jsonPath("$.fullName").value("Người dùng sv01"))
    }

    @Test
    fun `GET users id devices liet ke moi may cua dung tai khoan, moi nhat truoc, gom ca REVOKED, khong lo may cua nguoi khac`() {
        val a = device(studentId, "KEY-1", DeviceStatus.REVOKED)
        val b = device(studentId, "KEY-2", DeviceStatus.ACTIVE)
        val c = device(studentId, "KEY-3", DeviceStatus.PENDING)
        device(otherId, "KEY-OTHER", DeviceStatus.ACTIVE)
        val body = get("/api/admin/users/$studentId/devices", admin).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[0].id").value(c)).andExpect(jsonPath("$[1].id").value(b)).andExpect(jsonPath("$[2].id").value(a))
            .andExpect(jsonPath("$[2].status").value("REVOKED")).andExpect(jsonPath("$[0].username").value("sv01"))
            .andExpect(jsonPath("$[1].approvedAt").exists()).andExpect(jsonPath("$[0].approvedAt").doesNotExist())
            .andReturn().response.getContentAsString(Charsets.UTF_8)
        assertThat(body).doesNotContain("KEY-").doesNotContain("sv02")
        // Tài khoản có thật nhưng chưa có máy: danh sách rỗng, không phải 404
        get("/api/admin/users/${users.findByUsername("gv01")!!.id}/devices", admin).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
    }

    @Test
    fun `GET users id devices voi id khong ton tai la 404`() {
        get("/api/admin/users/99999/devices", admin).andExpect(status().isNotFound).andExpect(jsonPath("$.code").value("NOT_FOUND"))
    }

    @Test
    fun `khong phai admin thi 403 o moi endpoint thiet bi cua admin (ke ca xem may cua chinh minh), khong token thi 401`() {
        val id = device(studentId, "KEY-X", DeviceStatus.PENDING)
        for (token in listOf(student, teacher)) {
            get("/api/admin/devices/pending", token).andExpect(status().isForbidden)
            post("/api/admin/devices/$id/approve", token = token).andExpect(status().isForbidden)
            post("/api/admin/devices/$id/revoke", token = token).andExpect(status().isForbidden)
            get("/api/admin/users/$studentId/devices", token).andExpect(status().isForbidden)
        }
        get("/api/admin/users/$studentId/devices").andExpect(status().isUnauthorized)
        get("/api/admin/devices/pending").andExpect(status().isUnauthorized)
        assertThat(devices.findById(id).get().status).isEqualTo(DeviceStatus.PENDING)
    }

    @Test
    fun `duyet va thu hoi sai trang thai van tra loi cu (409), id khong co la 404`() {
        val active = device(studentId, "KEY-ACT", DeviceStatus.ACTIVE)
        post("/api/admin/devices/$active/approve", token = admin).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("NOT_PENDING"))
        post("/api/admin/devices/99999/approve", token = admin).andExpect(status().isNotFound)
        post("/api/admin/devices/$active/revoke", token = admin).andExpect(status().isOk)
        post("/api/admin/devices/$active/revoke", token = admin).andExpect(status().isConflict).andExpect(jsonPath("$.code").value("DEVICE_ALREADY_REVOKED"))
    }
}
