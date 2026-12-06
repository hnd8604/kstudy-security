package vn.edu.actvn.kstudy.api.common

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

// Thuần đơn vị (không cần Spring/Docker): IpAddresses.isLiteral quyết định giá trị nào được ghi vào audit_logs.ip
class IpAddressesTest {

    @Test
    fun `IPv4 va IPv6 hop le duoc chap nhan`() {
        listOf(
            "127.0.0.1", "203.0.113.9", "0.0.0.0", "255.255.255.255", "10.0.0.1",
            "::1", "::", "2001:db8::1", "fe80::1", "2001:0db8:0000:0000:0000:ff00:0042:8329", "::ffff:192.168.1.1",
            "0000:0000:0000:0000:0000:ffff:255.255.255.255", // đúng 45 ký tự
            "1::", "1:2:3:4:5:6:7::", "1:2:3:4:5:6:7:8",
        ).forEach { assertThat(IpAddresses.isLiteral(it)).describedAs(it).isTrue() }
    }

    @Test
    fun `chuoi khong phai IP bi tu choi, gom ten mien, nhieu IP, qua dai, ky tu la`() {
        listOf(
            "", " ", "localhost", "evil.example.com", "1.2.3.4, 5.6.7.8", "1.2.3.4:8080", "1.2.3", "1.2.3.4.5", "256.1.1.1", "999.1.1.1",
            "01.2.3.4", "1.2.3.-4", "a.b.c.d", "1.2.3.4 ", " 1.2.3.4", "-1.2.3.4", "1.2.3.4\n", "1.2.3.4%eth0", "[::1]",
            "1:2:3:4:5:6:7", "1:2:3:4:5:6:7:8:9", "1::2::3", ":1:2:3:4:5:6:7", "1:2:3:4:5:6:7:", ":::", "12345::1", "g::1",
            "::1.2.3", "::1.2.3.256", "1:2:3:4:5:6:7::8", "fe80::1%eth0",
            "x".repeat(100), "1".repeat(46), "<script>", "'; DROP TABLE audit_logs; --", "1.2.3.4\u0000",
        ).forEach { assertThat(IpAddresses.isLiteral(it)).describedAs(it.take(50)).isFalse() }
        assertThat(IpAddresses.isLiteral(null)).isFalse()
    }

    @Test
    fun `khoa gioi han tan suat - IPv4 giu nguyen, IPv4-mapped quy ve IPv4, IPv6 gop theo tien to 64 bit`() {
        mapOf(
            "203.0.113.7" to "203.0.113.7",
            "::ffff:203.0.113.7" to "203.0.113.7",
            "::FFFF:203.0.113.7" to "203.0.113.7",
            "0:0:0:0:0:ffff:cb00:7107" to "203.0.113.7",
            "::ffff:cb00:7107" to "203.0.113.7",
            "2001:db8:abcd:12::1" to "2001:db8:abcd:12::/64",
            "2001:DB8:ABCD:0012:ffff:ffff:ffff:ffff" to "2001:db8:abcd:12::/64",
            "2001:db8:abcd:12:0:0:0:99" to "2001:db8:abcd:12::/64",
            "2001:db8:abcd:13::1" to "2001:db8:abcd:13::/64",
            "::1" to "0:0:0:0::/64",
            "::" to "0:0:0:0::/64",
            "fe80::1" to "fe80:0:0:0::/64",
            "1::" to "1:0:0:0::/64",
            "::2:3:4:5" to "0:0:0:0::/64",
            "::ffff:0.0.0.0" to "0.0.0.0",
            "::fffe:203.0.113.7" to "0:0:0:0::/64", // không phải IPv4-mapped
        ).forEach { (input, key) -> assertThat(IpAddresses.rateLimitKey(input)).describedAs(input).isEqualTo(key) }
    }

    @Test
    fun `khoa gioi han tan suat cua chuoi la khong tra DNS, khong dai qua 45 ky tu, khong nem loi`() {
        listOf("localhost", "evil.example.com", "", "x".repeat(500), "1.2.3.4, 5.6.7.8", "::1%eth0", "1:2:3").forEach {
            val key = IpAddresses.rateLimitKey(it)
            assertThat(key.length).describedAs(it.take(20)).isLessThanOrEqualTo(IpAddresses.MAX_LENGTH)
        }
    }
}
