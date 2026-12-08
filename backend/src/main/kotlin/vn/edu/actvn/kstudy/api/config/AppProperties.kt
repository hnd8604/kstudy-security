package vn.edu.actvn.kstudy.api.config

import org.springframework.boot.context.properties.ConfigurationProperties
import java.time.Duration

// Toàn bộ cấu hình "app.*" trong application.yml. Các khóa bí mật lấy từ biến môi trường / file .env.
@ConfigurationProperties("app")
data class AppProperties(
    val jwt: Jwt,
    val crypto: Crypto,
    val qr: Qr,
    val security: Security = Security(),
    val rateLimit: RateLimit = RateLimit(),
    val storage: Storage = Storage(),
    val limits: Limits = Limits(),
    val leave: Leave = Leave(),
    val ai: Ai = Ai(),
    val seed: Seed = Seed(),
) {
    data class Jwt(
        val secret: String,
        val issuer: String = "kstudy-api",
        val accessTtl: Duration = Duration.ofMinutes(15),
        val refreshTtl: Duration = Duration.ofDays(14),
        // V7: mỗi request đã xác thực đọc users.token_version + enabled để biết token còn hiệu lực không. Kết quả được nhớ TỐI ĐA chừng này (theo id người dùng): đó cũng là độ trễ tối đa
        // giữa lúc admin vô hiệu hóa/đặt lại mật khẩu và lúc token cũ bị từ chối. 0 = không nhớ, đọc DB mỗi request (test dùng 0).
        val revocationCacheTtl: Duration = Duration.ofSeconds(5),
        // Trần số người dùng được nhớ. Khóa là id lấy từ token ĐÃ XÁC MINH chữ ký nên kẻ tấn công không tự chọn được; đầy thì người mới không được nhớ (đọc DB mỗi request), không bao giờ cho qua.
        val revocationCacheMaxEntries: Int = 10_000,
    )

    // Mỗi mục đích một khóa riêng (key separation): lộ một khóa không ảnh hưởng các khóa còn lại
    data class Crypto(
        val aesKey: String,   // AES-256-GCM cho dữ liệu nhạy cảm
        val hmacKey: String,  // HMAC cho blind index (tra cứu email đã mã hóa)
    )

    data class Qr(
        val secret: String,
        val stepSeconds: Long = 15,
        val graceSteps: Long = 1,
    )

    data class Security(
        val maxFailedLogins: Int = 5,
        val lockDuration: Duration = Duration.ofMinutes(15),
        val allowSelfRegister: Boolean = false,
        val maxClockSkew: Duration = Duration.ofSeconds(60),
        val maxLocationAccuracyMeters: Double = 150.0,
        val rejectMockLocation: Boolean = true,
        val rejectCompromisedDevice: Boolean = true,
        // Tắt mặc định: sinh viên hay bật Developer Options để cắm máy tính, chặn cứng sẽ chặn nhầm nhiều người
        val rejectDeveloperOptions: Boolean = false,
        // Bước 16: hạn dùng của mật khẩu tạm do server sinh (tạo tài khoản, đặt lại mật khẩu, import). Hết hạn: đăng nhập đúng mật khẩu vẫn bị 401 TEMP_PASSWORD_EXPIRED
        val tempPasswordTtl: Duration = Duration.ofHours(72),
    ) {
        // Hạn <= 0 sẽ làm MỌI mật khẩu tạm hết hạn ngay lúc cấp: lỗi cấu hình, không khởi động
        init {
            require(!tempPasswordTtl.isZero && !tempPasswordTtl.isNegative) { "app.security.temp-password-ttl phải dương" }
        }
    }

    // Giới hạn tần suất (mỗi cửa sổ 1 phút). HAI tầng (U4, NAT Wi-Fi trường: nhiều sinh viên cùng một IP):
    //  - theo IP kết nối TCP (bộ lọc chạy TRƯỚC Spring Security nên chưa biết người dùng là ai): đăng nhập/đăng ký (`authPerMinute`) giữ chặt vì là endpoint chưa xác thực;
    //    refresh/đăng xuất (`refreshPerMinute`) có bộ đếm riêng; các endpoint còn lại (đã xác thực) chỉ còn là "lưới đỡ" cao, đủ cho cả một lớp sau một IP;
    //  - theo id người dùng (`user*`, bộ lọc chạy SAU Spring Security): đây mới là trần thật cho endpoint đã xác thực, đổi IP không né được.
    // Dải NAT tin cậy (`trustedNatCidrs`, mặc định rỗng) nhân trần IP (phút và đồng thời) lên `trustedNatMultiplier` lần. IP lấy từ socket, không từ header nào.
    data class RateLimit(
        // Đăng nhập, đăng ký (chưa xác thực), theo IP
        val authPerMinute: Int = 10,
        // Điểm danh: trần IP là lưới đỡ (lớp 60 sinh viên điểm danh trong một phút); trần thật theo người dùng ở userCheckInPerMinute
        val checkInPerMinute: Int = 300,
        // Mọi endpoint đã xác thực còn lại (cả đổi mật khẩu): lưới đỡ theo IP
        val generalPerMinute: Int = 1200,
        // Đăng nhập đếm thêm theo tên đăng nhập (đã chuẩn hóa), nên đổi IP cũng không né được
        val loginPerUsernamePerMinute: Int = 10,
        // Tải tệp minh chứng (mỗi lần giải mã tốn RAM), đếm theo IP, ngoài giới hạn chung: lưới đỡ
        val downloadPerMinute: Int = 300,
        // Trần số khóa (IP) của mỗi bộ đếm theo IP và của bộ đếm theo tên đăng nhập. Đầy thì khóa mới được cho qua và có cảnh báo
        // (fail-open, xem FixedWindowRateLimiter). Bộ đếm theo tên đăng nhập có trần riêng: khóa do kẻ tấn công chọn tự do.
        val maxKeys: Int = 50_000,
        val loginUsernameMaxKeys: Int = 20_000,
        // POST /api/auth/refresh và /api/auth/logout theo IP, tách khỏi bộ đếm đăng nhập (app đăng nhập lại/làm mới token theo chu kỳ 15 phút của access token)
        val refreshPerMinute: Int = 60,
        // Trần THẬT của endpoint đã xác thực, theo id trong token (không phụ thuộc IP)
        val userAuthPerMinute: Int = 10,        // /api/auth/* đã xác thực (đổi mật khẩu: tốn bcrypt, và chặn dò mật khẩu hiện tại bằng token bị lộ)
        val userCheckInPerMinute: Int = 20,
        val userGeneralPerMinute: Int = 120,
        val userDownloadPerMinute: Int = 30,
        // Dải CIDR (IPv4/IPv6, vd "192.168.10.0/24") của mạng NAT mà máy chủ tin: IP kết nối trong dải được nhân các trần THEO IP (phút và số request đồng thời) lên
        // trustedNatMultiplier lần. Mặc định rỗng = không dải nào. Chỉ dùng IP của socket; KHÔNG BAO GIỜ đọc header (X-Forwarded-For...).
        val trustedNatCidrs: List<String> = emptyList(),
        val trustedNatMultiplier: Int = 10,
        // V3: số phản hồi 401 tối đa mỗi IP mỗi phút của endpoint ĐÃ XÁC THỰC (token sai/hết hạn/bị thu hồi, hoặc không token). Vượt thì request kế tiếp từ IP đó tới endpoint cần xác thực
        // nhận 429 tới hết cửa sổ. Không đếm 401 của đăng nhập/đăng ký (đã có authPerMinute) và refresh/logout (refreshPerMinute). IP trong trustedNatCidrs được nhân trustedNatMultiplier
        // như nhóm GENERAL: cả lớp sau một IP NAT cùng hết hạn access token (cấp cùng lúc) và mỗi máy sinh một 401 hợp lệ trước khi làm mới, nên trần phải đủ cho cả lớp.
        val unauthorizedPerMinute: Int = 60,
        // Bước 15, THEO NGƯỜI DÙNG (UserRateLimitFilter), cộng thêm vào trần chung userGeneralPerMinute:
        // trợ lý AI (POST /api/ai/chat): mỗi lượt tốn tiền/hạn mức Gemini nên giới hạn theo phút VÀ theo ngày (cửa sổ 24 giờ cố định theo đồng hồ UTC);
        // nhập hàng loạt sinh viên (POST /api/admin/users/import): mỗi dòng một lần bcrypt nên rất tốn CPU.
        val aiPerMinute: Int = 10,
        val aiPerDay: Int = 100,
        val importPerMinute: Int = 3,
        // Bước 16, THEO NGƯỜI DÙNG: GET /api/attendance/overview (mỗi lần trả cả phiên và bản ghi của tối đa 10-50 lớp nên tốn DB/CPU hơn endpoint thường)
        val overviewPerMinute: Int = 30,
    )

    // Lưu file minh chứng đơn xin nghỉ. dir phải nằm NGOÀI webroot và chỉ tiến trình server được đọc/ghi.
    data class Storage(
        val dir: String = "./data/uploads",
        val maxFileBytes: Long = 5L * 1024 * 1024,
        val maxFilesPerRequest: Int = 3,
        // Tổng dung lượng tệp mỗi sinh viên được tải lên trong cửa sổ quotaWindowDays ngày (mọi lớp, mọi trạng thái đơn)
        val maxBytesPerStudentInWindow: Long = 50L * 1024 * 1024,
        val quotaWindowDays: Long = 30,
        // Số lượt tải tệp minh chứng được xử lý ĐỒNG THỜI. Mỗi lượt giữ vài bản sao của cả tệp trong RAM (đọc + giải mã), nên không
        // giới hạn thì nhiều lượt cùng lúc là hết heap (OOM). Hết chỗ thì trả 429 ngay, không xếp hàng.
        val maxConcurrentDownloads: Int = 4,
        // Số lượt UPLOAD multipart được xử lý đồng thời trên toàn máy chủ (thay limit_conn của Nginx trước đây). Mỗi lượt có thể
        // chiếm tới max-request-size (17 MB) trong tmpfs /tmp và vài chục MB heap lúc kiểm tra + mã hóa tệp. Hết chỗ thì 429 ngay.
        val maxConcurrentUploads: Int = 2,
        // Mỗi NGƯỜI DÙNG (id trong token) chỉ được giữ tối đa chừng này lượt upload cùng lúc, ngoài trần toàn hệ thống: một sinh viên mở 2 upload
        // nhỏ giọt không chiếm hết chỗ của người khác (T3). Client gửi đơn tuần tự nên 1 là đủ.
        val maxConcurrentUploadsPerUser: Int = 1,
        // Mỗi người dùng tối đa chừng này lượt tải tệp cùng lúc (T5). Sinh viên còn không được chiếm hết chỗ: luôn chừa maxConcurrentDownloads / 4 chỗ
        // (mặc định 4 chỗ -> 1 chỗ) cho giảng viên/admin, nên một lớp sinh viên đọc chậm không chặn được giảng viên xem minh chứng.
        val maxConcurrentDownloadsPerUser: Int = 2,
        // Tổng thời gian tối đa để ghi xong một response tải tệp (application.yml đưa cùng giá trị này vào spring.mvc.async.request-timeout)
        val downloadTimeout: Duration = Duration.ofSeconds(30),
    )

    // Giới hạn cho thân request và số request đồng thời (T1, T2). Thay các lớp bảo vệ trước đây do Nginx đảm nhiệm.
    data class Limits(
        // Thân KHÔNG phải multipart tối đa chừng này byte: quá thì 413 ngay (theo Content-Length) hoặc khi đếm (chunked). Cũng là trần tài liệu JSON của Jackson.
        val maxBodyBytes: Long = 64L * 1024,
        // Số request đang xử lý ĐỒNG THỜI tối đa theo IP kết nối (không tính cổng quản trị). Vượt thì 429 ngay, không xếp hàng.
        val maxConcurrentRequestsPerIp: Int = 8,
        // Tổng thời gian tối đa để client gửi hết thân, tính từ lúc máy chủ bắt đầu đọc thân. Quá hạn thì 408 và đóng kết nối.
        val jsonReadTimeout: Duration = Duration.ofSeconds(10),
        val multipartReadTimeout: Duration = Duration.ofSeconds(90),
        // Chuỗi dài nhất Jackson chịu đọc (lớp phòng thủ thứ hai sau bộ lọc kích thước thân)
        val maxJsonStringLength: Int = 16_000,
    )

    // Hạn mức và cửa sổ ngày của đơn xin nghỉ
    data class Leave(
        // Số đơn PENDING tối đa của một sinh viên trong một lớp
        val maxPendingPerClass: Int = 5,
        val maxPastDays: Long = 30,
        val maxFutureDays: Long = 60,
        // Đơn gắn phiên: phiên không được mở quá số ngày này trước hôm nay
        val maxSessionAgeDays: Long = 30,
    )

    // Trợ lý AI (proxy Gemini, bước 15). Khóa lấy từ biến môi trường APP_GEMINI_API_KEY (backend/.env), KHÔNG có trong APK; rỗng thì POST /api/ai/chat trả 503 AI_DISABLED.
    // Khóa chỉ đi trong header `x-goog-api-key`, không bao giờ nằm trong URL, log hay phản hồi.
    data class Ai(
        val apiKey: String = "",
        val model: String = "gemini-3.5-flash",
        val baseUrl: String = "https://generativelanguage.googleapis.com",
        // Tổng thời gian chờ Gemini trả lời; quá hạn thì 503 AI_BUSY
        val timeout: Duration = Duration.ofSeconds(20),
        // Số lượt gọi Gemini ĐỒNG THỜI tối đa trên toàn máy chủ (mỗi lượt giữ một luồng Tomcat tới 20 giây; threads.max = 50): hết chỗ thì 503 AI_BUSY ngay, không xếp hàng
        val maxConcurrent: Int = 16,
        // Trần token đầu ra gửi cho Gemini. Mô hình có "suy nghĩ" (gemini-3.x) tính cả token suy nghĩ vào trần này: đặt thấp thì suy nghĩ ăn hết và câu trả lời rỗng (MAX_TOKENS)
        val maxOutputTokens: Int = 8192,
        // Trần số byte đọc từ phản hồi của Gemini (chống phản hồi khổng lồ làm đầy heap); quá trần thì 503 AI_BUSY
        val maxResponseBytes: Int = 2_000_000,
    ) {
        // Không bao giờ in khóa (toString của data class sẽ lộ nó vào log nếu ai đó log cả cấu hình)
        override fun toString() = "Ai(enabled=${apiKey.isNotBlank()}, model=$model, baseUrl=$baseUrl, timeout=$timeout, maxConcurrent=$maxConcurrent, maxOutputTokens=$maxOutputTokens, maxResponseBytes=$maxResponseBytes)"
    }

    data class Seed(
        val enabled: Boolean = false,
        val password: String = "",
    )
}
