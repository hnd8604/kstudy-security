package vn.edu.actvn.kstudy.api.common

import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component
import vn.edu.actvn.kstudy.api.config.AppProperties

// Một dải CIDR (IPv4 hoặc IPv6) đã đổi về dạng 128 bit: IPv4 a.b.c.d/n thành ::ffff:a.b.c.d/(96+n), nên một địa chỉ IPv4 và dạng IPv4-mapped của nó khớp cùng một dải.
class Cidr private constructor(private val network: ByteArray, private val prefixBits: Int) {
    fun matches(address: ByteArray): Boolean {
        val fullBytes = prefixBits / 8
        for (i in 0 until fullBytes) if (network[i] != address[i]) return false
        val rest = prefixBits % 8
        if (rest == 0) return true
        val mask = (0xFF shl (8 - rest)) and 0xFF
        return (network[fullBytes].toInt() and mask) == (address[fullBytes].toInt() and mask)
    }

    companion object {
        // Ném IllegalArgumentException (thông báo tiếng Việt) nếu không phải IP/CIDR hợp lệ; ứng dụng không khởi động với cấu hình sai
        fun parse(text: String): Cidr {
            val trimmed = text.trim()
            val host = trimmed.substringBefore('/')
            val bytes = IpAddresses.toBytes(host)
                ?: throw IllegalArgumentException("app.rate-limit.trusted-nat-cidrs: '$trimmed' không phải địa chỉ IP/CIDR hợp lệ (chỉ nhận địa chỉ dạng số, ví dụ 192.168.10.0/24)")
            val maxPrefix = if (host.contains(':')) 128 else 32
            val prefix = if (trimmed.contains('/')) {
                trimmed.substringAfter('/').toIntOrNull()
                    ?: throw IllegalArgumentException("app.rate-limit.trusted-nat-cidrs: '$trimmed' có độ dài tiền tố không phải số")
            } else {
                maxPrefix
            }
            require(prefix in 1..maxPrefix) { "app.rate-limit.trusted-nat-cidrs: '$trimmed' có tiền tố phải từ 1 đến $maxPrefix (không chấp nhận /0: tin cả Internet)" }
            // Dải ghi dạng IPv4 (hoặc IPv4-mapped ghi theo IPv6 với tiền tố IPv4) quy về 128 bit bằng cách cộng 96
            val bits = if (!host.contains(':')) 96 + prefix else prefix
            return Cidr(bytes, bits)
        }
    }
}

// Mạng NAT mà máy chủ TIN (U4): một Wi-Fi trường cho cả lớp 60 sinh viên cùng ra một IP. Địa chỉ kết nối (request.remoteAddr, IP của socket TCP) nằm trong một dải
// cấu hình (app.rate-limit.trusted-nat-cidrs) thì các trần THEO IP (số request mỗi phút và số request đồng thời) được nhân với trusted-nat-multiplier, TRỪ nhóm chưa xác thực
// AUTH/TOKEN (không nhân, xem RateLimitFilter) và trần đồng thời bị kẹp ở threads.max / 2 (V2, xem scaleConcurrent).
// Mặc định không có dải nào (hệ số luôn 1). KHÔNG BAO GIỜ nhìn header (X-Forwarded-For, Forwarded, X-Real-IP): client tự đặt được, nên kẻ tấn công chọn IP của mình
// để hưởng hệ số cao. Địa chỉ không phải IP dạng chữ (không xảy ra với Tomcat) thì không khớp dải nào.
@Component
class NatPolicy(props: AppProperties) {
    private val networks: List<Cidr> = props.rateLimit.trustedNatCidrs.filter { it.isNotBlank() }.map(Cidr::parse)
    val multiplier: Int = props.rateLimit.trustedNatMultiplier.coerceIn(1, MAX_MULTIPLIER)

    init {
        if (networks.isNotEmpty()) {
            log.info("Tin {} dải NAT: trần giới hạn theo IP nhân {} cho kết nối đến từ các dải này", networks.size, multiplier)
        }
    }

    // 1 nếu không phải dải NAT tin cậy
    fun multiplierFor(remoteAddr: String?): Int {
        if (networks.isEmpty()) return 1
        val bytes = IpAddresses.toBytes(remoteAddr) ?: return 1
        return if (networks.any { it.matches(bytes) }) multiplier else 1
    }

    companion object {
        const val MAX_MULTIPLIER = 1000
        private val log = LoggerFactory.getLogger(NatPolicy::class.java)

        // Trần đã nhân hệ số, không tràn Int
        fun scale(limit: Int, multiplier: Int): Int = (limit.toLong() * multiplier).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        // Trần số request ĐỒNG THỜI của một IP (V2). IP thường (multiplier = 1) giữ nguyên trần gốc. IP trong dải NAT tin cậy được nhân hệ số NHƯNG bị kẹp ở một nửa số luồng
        // xử lý của Tomcat (threads.max / 2): nhân 8 x 10 = 80 lớn hơn cả 50 luồng thì một máy trong dải tin cậy chiếm hết luồng, làm mọi người khác nhận lỗi. Không bao giờ
        // thấp hơn trần gốc (threads.max nhỏ bất thường không được làm IP NAT bị chặt hơn IP thường).
        fun scaleConcurrent(limit: Int, multiplier: Int, threadsMax: Int): Int =
            if (multiplier <= 1) limit else scale(limit, multiplier).coerceAtMost(threadsMax / 2).coerceAtLeast(limit)
    }
}
