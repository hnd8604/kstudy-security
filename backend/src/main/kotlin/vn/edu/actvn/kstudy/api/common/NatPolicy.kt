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
        const val MIN_IPV4_PREFIX = 8
        const val MIN_IPV6_PREFIX = 32
        // ::ffff:0.0.0.0 – đại diện vùng IPv4-mapped
        private val IPV4_MAPPED_ZERO = ByteArray(16).also { it[10] = 0xff.toByte(); it[11] = 0xff.toByte() }

        // ::ffff:a.b.c.d (16 byte: 10 byte 0, 2 byte 0xff)
        private fun isIpv4Mapped(b: ByteArray) =
            b.size == 16 && (0 until 10).all { b[it] == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte()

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
            // V5: chặn dải quá rộng ghép lại thành "cả Internet" (0.0.0.0/1 + 128.0.0.0/1, ::/1, ::ffff:0:0/96 = cả IPv4).
            // Tối thiểu /8 cho IPv4 (kể cả IPv4-mapped: 96 + 8 bit), /32 cho IPv6. Dải NAT của trường thực tế là /16–/32 (xem README, N3).
            val ipv4 = !host.contains(':') || isIpv4Mapped(bytes)
            val minBits = if (ipv4) 96 + MIN_IPV4_PREFIX else MIN_IPV6_PREFIX
            // L1: dải IPv6 ngắn hơn /104 mà bao trọn vùng IPv4-mapped (vd ::/32, ::/95) thì khớp MỌI client IPv4 (được quy về ::ffff:a.b.c.d)
            val coversAllIpv4 = bits < 96 + MIN_IPV4_PREFIX && Cidr(bytes, bits).matches(IPV4_MAPPED_ZERO)
            require(bits >= minBits && !coversAllIpv4) {
                "app.rate-limit.trusted-nat-cidrs: '$trimmed' quá rộng (tối thiểu /$MIN_IPV4_PREFIX với IPv4, /$MIN_IPV6_PREFIX với IPv6); chỉ khai dải NAT của trường"
            }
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
