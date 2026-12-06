package vn.edu.actvn.kstudy.api.common

// Kiểm tra chuỗi có đúng là địa chỉ IP (IPv4 hoặc IPv6 dạng chữ) hay không, bằng cách tự phân tích chuỗi.
// KHÔNG dùng InetAddress.getByName: với chuỗi không phải IP nó sẽ tra DNS, mà chuỗi này có thể do kẻ tấn công điều khiển.
object IpAddresses {
    // VARCHAR(45) của cột audit_logs.ip là độ dài tối đa của IPv6 dạng IPv4-mapped
    const val MAX_LENGTH = 45

    fun isLiteral(value: String?): Boolean {
        if (value.isNullOrEmpty() || value.length > MAX_LENGTH) return false
        return if (value.contains(':')) isIpv6(value) else isIpv4(value)
    }

    // Khóa đếm giới hạn tần suất theo địa chỉ. Chỉ phân tích chuỗi (không tra DNS) và chỉ khi isLiteral đã xác nhận đúng là IP:
    //  - IPv4: giữ nguyên.
    //  - IPv4-mapped (::ffff:a.b.c.d, kể cả dạng hex ::ffff:102:304): quy về IPv4 a.b.c.d, để một máy không có hai bộ đếm.
    //  - IPv6 khác: chỉ giữ 64 bit đầu (tiền tố /64). Một thuê bao IPv6 thường được cấp nguyên một /64 (2^64 địa chỉ),
    //    nếu đếm theo địa chỉ đầy đủ thì đổi vài nhóm cuối mỗi request là mỗi lần một bộ đếm mới, không bao giờ bị chặn.
    // Chuỗi không phải IP (remoteAddr lạ) được cắt ngắn và dùng nguyên văn: khóa trong RAM không bao giờ dài tùy ý.
    fun rateLimitKey(ip: String): String {
        if (!isLiteral(ip) || !ip.contains(':')) return ip.take(MAX_LENGTH)
        val g = parseIpv6(ip) ?: return ip.take(MAX_LENGTH)
        if ((0..4).all { g[it] == 0 } && g[5] == 0xFFFF) {
            return "${g[6] ushr 8}.${g[6] and 0xFF}.${g[7] ushr 8}.${g[7] and 0xFF}"
        }
        return "%x:%x:%x:%x::/64".format(g[0], g[1], g[2], g[3])
    }

    // Địa chỉ dạng chữ -> 16 byte (IPv4 đổi sang dạng IPv4-mapped ::ffff:a.b.c.d), hoặc null nếu không đúng là IP. Chỉ phân tích chuỗi, không tra DNS.
    // Dùng để so khớp CIDR (NatPolicy): mọi địa chỉ về cùng một dạng 128 bit nên IPv4 và IPv4-mapped IPv6 khớp cùng một dải.
    fun toBytes(ip: String?): ByteArray? {
        if (!isLiteral(ip)) return null
        val out = ByteArray(16)
        if (!ip!!.contains(':')) {
            val o = ip.split('.').map { it.toInt() }
            out[10] = 0xFF.toByte(); out[11] = 0xFF.toByte()
            for (i in 0..3) out[12 + i] = o[i].toByte()
            return out
        }
        val g = parseIpv6(ip) ?: return null
        for (i in 0..7) { out[2 * i] = (g[i] ushr 8).toByte(); out[2 * i + 1] = (g[i] and 0xFF).toByte() }
        return out
    }

    // Tách IPv6 (đã qua isLiteral) thành 8 nhóm 16 bit
    private fun parseIpv6(s: String): IntArray? {
        var body = s
        val lastColon = s.lastIndexOf(':')
        val last = s.substring(lastColon + 1)
        if (last.contains('.')) {
            val o = last.split('.').map { it.toInt() }
            body = s.substring(0, lastColon + 1) + "%x:%x".format((o[0] shl 8) or o[1], (o[2] shl 8) or o[3])
        }
        val doubleColon = body.indexOf("::")
        val groups = if (doubleColon >= 0) {
            val head = body.substring(0, doubleColon).split(':').filter { it.isNotEmpty() }
            val tail = body.substring(doubleColon + 2).split(':').filter { it.isNotEmpty() }
            head + List(8 - head.size - tail.size) { "0" } + tail
        } else {
            body.split(':')
        }
        if (groups.size != 8) return null
        return IntArray(8) { groups[it].toInt(16) }
    }

    private fun isIpv4(s: String): Boolean {
        val parts = s.split('.')
        return parts.size == 4 && parts.all { p ->
            p.length in 1..3 && p.all { it in '0'..'9' } && p.toInt() <= 255 && (p.length == 1 || p[0] != '0')
        }
    }

    private fun isIpv6(s: String): Boolean {
        if (!s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return false
        val doubleColon = s.indexOf("::")
        if (doubleColon != s.lastIndexOf("::")) return false // tối đa một "::"
        if (s.contains(":::")) return false

        // Phần cuối có thể là IPv4 (::ffff:1.2.3.4), tính bằng 2 nhóm
        val groupsNeeded = 8
        var body = s
        val lastColon = s.lastIndexOf(':')
        if (s.substring(lastColon + 1).contains('.')) {
            if (!isIpv4(s.substring(lastColon + 1))) return false
            body = s.substring(0, lastColon + 1) + "0:0"
        }
        val groups: List<String>
        if (doubleColon >= 0) {
            val head = body.substringBefore("::").let { if (it.isEmpty()) emptyList() else it.split(':') }
            val tail = body.substringAfter("::").let { if (it.isEmpty()) emptyList() else it.split(':') }
            if (head.size + tail.size > groupsNeeded - 1) return false // "::" thay ít nhất một nhóm
            groups = head + tail
        } else {
            groups = body.split(':')
            if (groups.size != groupsNeeded) return false
        }
        return groups.all { it.length in 1..4 && it.all { c -> c != '.' } }
    }
}
