package vn.edu.actvn.kstudy.data.remote

import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate

// CA riêng + chứng chỉ server giả lập đúng cách backend/scripts/gen-certs.sh tạo (EC P-256, SAN localhost/127.0.0.1)
class TestTls {
    val ca: HeldCertificate = HeldCertificate.Builder().certificateAuthority(0).commonName("Test CA").ecdsa256().build()
    val serverCert: HeldCertificate = HeldCertificate.Builder()
        .signedBy(ca).commonName("kstudy-api").ecdsa256()
        .addSubjectAlternativeName("localhost").addSubjectAlternativeName("127.0.0.1")
        .build()

    val caPem: ByteArray get() = ca.certificatePem().toByteArray()

    fun startHttps(server: MockWebServer, cert: HeldCertificate = serverCert, issuer: HeldCertificate = ca) {
        val handshake = HandshakeCertificates.Builder().heldCertificate(cert, issuer.certificate).build()
        server.useHttps(handshake.sslSocketFactory(), false)
        server.start()
    }
}

class MemoryTokenStore(var refresh: String? = null) : TokenStore {
    var cleared = 0
    override fun refreshToken(): String? = refresh
    override fun saveRefreshToken(token: String) {
        refresh = token
    }
    override fun clear() {
        refresh = null
        cleared++
    }
}

fun tokenJson(access: String, refresh: String) =
    """{"accessToken":"$access","refreshToken":"$refresh","tokenType":"Bearer","expiresIn":900,
       "user":{"id":7,"username":"sv01","role":"STUDENT","fullName":"Lê Văn An","studentCode":"AT180101",
       "email":null,"phone":null,"mustChangePassword":false,"enabled":true}}"""
