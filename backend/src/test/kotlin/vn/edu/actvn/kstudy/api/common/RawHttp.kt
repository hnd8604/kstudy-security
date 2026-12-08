package vn.edu.actvn.kstudy.api.common

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext

// Máy khách HTTP/1.1 thô cho test: gửi từng byte theo ý muốn (thân nhỏ giọt, Content-Length nói dối, chunked) và đọc ĐỦ một response (dòng trạng thái, header, thân
// theo Content-Length / chunked / tới khi đóng). HttpClient của JDK không làm được các việc trên.
class RawResponse(val statusLine: String, val headers: Map<String, String>, val body: String) {
    val status: Int get() = statusLine.split(" ").getOrNull(1)?.toIntOrNull() ?: -1
    fun header(name: String): String? = headers[name.lowercase()]
    override fun toString() = "$statusLine | $headers | $body"
}

class RawConnection(val socket: Socket) : AutoCloseable {
    private val input: InputStream = socket.getInputStream()

    fun send(text: String) = send(text.toByteArray(Charsets.UTF_8))

    fun send(bytes: ByteArray) {
        socket.getOutputStream().write(bytes)
        socket.getOutputStream().flush()
    }

    // Thân JSON hợp lệ đầy đủ
    fun post(path: String, json: String, extraHeaders: String = "") =
        send(
            "POST $path HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\n$extraHeaders" +
                "Content-Length: ${json.toByteArray(Charsets.UTF_8).size}\r\n\r\n$json"
        )

    // Chỉ header khai Content-Length = declared và `sent` đầu thân, KHÔNG gửi tiếp: request "treo" ở bước đọc thân
    fun postPartial(path: String, declared: Int, sent: String = "{\"username\":\"", extraHeaders: String = "") =
        send("POST $path HTTP/1.1\r\nHost: l\r\nContent-Type: application/json\r\n$extraHeaders" + "Content-Length: $declared\r\n\r\n$sent")

    fun get(path: String, extraHeaders: String = "", close: Boolean = true) =
        send("GET $path HTTP/1.1\r\nHost: l\r\n${if (close) "Connection: close\r\n" else ""}$extraHeaders\r\n")

    private fun readLine(): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1)
            if (b == '\n'.code) return out.toString(Charsets.ISO_8859_1).trimEnd('\r')
            out.write(b)
        }
    }

    // Trả null nếu không nhận được response trong soTimeout (hoặc server đóng mà không trả gì)
    fun readResponse(): RawResponse? {
        val statusLine = try { readLine() } catch (e: SocketTimeoutException) { null } catch (e: IOException) { null } ?: return null
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine() ?: break
            if (line.isEmpty()) break
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val body = ByteArrayOutputStream()
        try {
            val length = headers["content-length"]?.toIntOrNull()
            when {
                headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> {
                    while (true) {
                        val size = readLine()?.substringBefore(';')?.trim()?.toIntOrNull(16) ?: break
                        if (size == 0) {
                            // Khúc cuối: đọc hết phần trailer cho tới dòng trống để response kế tiếp trên cùng kết nối bắt đầu đúng chỗ
                            while (true) if (readLine().isNullOrEmpty()) break
                            break
                        }
                        body.write(input.readNBytes(size))
                        readLine() // CRLF sau mỗi khúc
                    }
                }
                length != null -> body.write(input.readNBytes(length))
                else -> body.write(input.readAllBytes())
            }
        } catch (e: IOException) {
            // thân bị cụt: trả phần đã có
        }
        return RawResponse(statusLine, headers, body.toString(Charsets.UTF_8))
    }

    // Mili giây cho tới khi server đóng kết nối (đọc ra -1 hoặc lỗi), hoặc null nếu quá maxMillis vẫn mở
    fun millisUntilClosed(maxMillis: Long): Long? {
        val start = System.nanoTime()
        val previousTimeout = socket.soTimeout
        socket.soTimeout = 100
        try {
            while (TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < maxMillis) {
                try {
                    if (input.read() < 0) return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                } catch (e: SocketTimeoutException) {
                    // vẫn mở
                } catch (e: IOException) {
                    return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                }
            }
            return null
        } finally {
            runCatching { socket.soTimeout = previousTimeout }
        }
    }

    override fun close() {
        runCatching { socket.close() }
    }

    companion object {
        fun open(port: Int, from: String? = null, soTimeoutMillis: Int = 8000): RawConnection {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.soTimeout = soTimeoutMillis
            if (from != null) socket.bind(InetSocketAddress(from, 0))
            socket.connect(InetSocketAddress("127.0.0.1", port), 5000)
            return RawConnection(socket)
        }

        // HTTPS tới cổng chính (chỉ tin chứng chỉ test)
        fun openTls(port: Int, context: SSLContext, soTimeoutMillis: Int = 8000): RawConnection {
            val socket = context.socketFactory.createSocket("127.0.0.1", port)
            socket.tcpNoDelay = true
            socket.soTimeout = soTimeoutMillis
            (socket as javax.net.ssl.SSLSocket).startHandshake()
            return RawConnection(socket)
        }
    }
}
