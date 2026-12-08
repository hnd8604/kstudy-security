package vn.edu.actvn.kstudy.api.leave

import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import org.springframework.web.multipart.MultipartFile
import vn.edu.actvn.kstudy.api.common.ApiException
import vn.edu.actvn.kstudy.api.config.AppProperties
import vn.edu.actvn.kstudy.api.crypto.CryptoService
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.text.Normalizer
import java.util.Base64
import java.util.UUID

// File đã qua kiểm tra, còn nằm trong RAM (tối đa app.storage.max-file-bytes)
class InspectedFile(
    val bytes: ByteArray,
    val contentType: String,
    val displayName: String,
)

// Nơi duy nhất đụng tới đĩa cho file minh chứng.
//  - Không tin client: loại file xác định bằng magic bytes, không dùng Content-Type hay đuôi file client gửi.
//  - Tên file trên đĩa là UUID server sinh; đường dẫn không bao giờ ghép từ input của client.
//  - Nội dung file mã hóa AES-256-GCM khi lưu (xem encode/decode).
@Component
class AttachmentStorage(props: AppProperties, private val crypto: CryptoService) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val root: Path = Path.of(props.storage.dir).toAbsolutePath().normalize()
    val maxFileBytes: Long = props.storage.maxFileBytes
    val maxFiles: Int = props.storage.maxFilesPerRequest

    fun inspect(file: MultipartFile): InspectedFile {
        if (file.isEmpty) throw ApiException.badRequest("EMPTY_FILE", "Tệp minh chứng rỗng")
        if (file.size > maxFileBytes) throw tooLarge()
        val bytes = file.bytes
        if (bytes.isEmpty()) throw ApiException.badRequest("EMPTY_FILE", "Tệp minh chứng rỗng")
        if (bytes.size > maxFileBytes) throw tooLarge()

        val type = detectType(bytes) ?: throw ApiException(
            HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_FILE_TYPE", "Chỉ chấp nhận tệp JPEG, PNG hoặc PDF",
        )
        return InspectedFile(bytes, type.mime, sanitizeName(file.originalFilename, type))
    }

    // Trả về tên file trên đĩa (UUID). CREATE_NEW: không bao giờ ghi đè file có sẵn.
    // Lỗi I/O (IOException là ngoại lệ checked, Spring mặc định KHÔNG rollback với nó) được đổi thành UncheckedIOException,
    // và file ghi dở (đĩa đầy giữa chừng) bị xóa ngay để không để lại file rác.
    fun save(bytes: ByteArray): String {
        val name = UUID.randomUUID().toString()
        val path = resolve(name)
        try {
            ensureRoot()
            Files.write(path, encode(bytes).toByteArray(Charsets.UTF_8), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
        } catch (e: IOException) {
            if (e !is FileAlreadyExistsException) runCatching { Files.deleteIfExists(path) }
            log.error("Không ghi được file minh chứng {}", name) // chỉ ghi tên UUID; chi tiết lỗi nằm trong ngoại lệ
            throw UncheckedIOException("Không lưu được tệp minh chứng", e)
        }
        return name
    }

    // Giữ số bản sao của cả tệp trong RAM ở mức thấp nhất mà không đổi định dạng tệp trên đĩa (R3): đọc byte thô, giải mã thẳng
    // từ byte[] sang byte[] (không đi qua String), rồi giải Base64 ra nội dung. Mỗi bước trung gian là một hàm riêng để bản sao
    // của bước trước hết phạm vi (có thể thu gom) ngay khi bước sau xong, thay vì sống tới hết hàm.
    fun load(storedName: String): ByteArray = decodeFromBase64(decryptFile(readRaw(storedName)))

    private fun readRaw(storedName: String): ByteArray = try {
        Files.readAllBytes(resolve(storedName))
    } catch (e: NoSuchFileException) {
        log.error("Thiếu file minh chứng trên đĩa: {}", storedName) // chỉ ghi tên UUID, không ghi nội dung
        throw ApiException.notFound("Không tìm thấy tệp minh chứng")
    }

    private fun decryptFile(raw: ByteArray): ByteArray = crypto.decryptToBytes(raw)

    private fun decodeFromBase64(base64Ascii: ByteArray): ByteArray = Base64.getDecoder().decode(base64Ascii)

    fun delete(storedName: String) {
        try {
            Files.deleteIfExists(resolve(storedName))
        } catch (e: Exception) {
            log.warn("Không xóa được file minh chứng {}", storedName)
        }
    }

    // CryptoService hiện chỉ mã hóa String, nên đưa byte[] qua Base64 rồi mã hóa (AES-256-GCM, IV ngẫu nhiên mỗi file).
    // Đổi lại: file trên đĩa to hơn khoảng 78%. Nếu sau này CryptoService có encryptBytes thì chỉ cần sửa hai hàm này.
    private fun encode(bytes: ByteArray): String = crypto.encrypt(Base64.getEncoder().encodeToString(bytes))

    // storedName lấy từ DB, nhưng vẫn kiểm tra lại: đúng dạng UUID và nằm trong thư mục gốc (phòng DB bị sửa)
    private fun resolve(storedName: String): Path {
        require(UUID_PATTERN.matches(storedName)) { "Tên tệp lưu trữ không hợp lệ" }
        val path = root.resolve(storedName).normalize()
        require(path.parent == root) { "Đường dẫn tệp lưu trữ không hợp lệ" }
        return path
    }

    private fun ensureRoot() {
        if (Files.isDirectory(root)) return
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(root, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        } else {
            Files.createDirectories(root)
        }
    }

    private fun tooLarge() = ApiException(
        HttpStatus.CONTENT_TOO_LARGE, "FILE_TOO_LARGE", "Mỗi tệp tối đa ${maxFileBytes / (1024 * 1024)} MB",
    )

    private enum class FileType(val mime: String, val extension: String) {
        JPEG("image/jpeg", "jpg"),
        PNG("image/png", "png"),
        PDF("application/pdf", "pdf"),
    }

    private fun detectType(b: ByteArray): FileType? = when {
        b.startsWith(JPEG_MAGIC) -> FileType.JPEG
        b.startsWith(PNG_MAGIC) -> FileType.PNG
        b.startsWith(PDF_MAGIC) -> FileType.PDF
        else -> null
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    // Tên hiển thị: bỏ thư mục, chỉ giữ chữ/số/khoảng trắng/_/-, đuôi file lấy theo loại đã xác định (không theo tên client)
    private fun sanitizeName(raw: String?, type: FileType): String {
        val name = Normalizer.normalize(raw.orEmpty(), Normalizer.Form.NFC).substringAfterLast('/').substringAfterLast('\\')
        val stem = if (name.contains('.')) name.substringBeforeLast('.') else name
        val base = stem
            .replace(UNSAFE_CHARS, "_")
            .trim(' ', '_', '.')
            .take(80)
            .ifBlank { "minh-chung" }
        return "$base.${type.extension}"
    }

    private companion object {
        val JPEG_MAGIC = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())
        val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val PDF_MAGIC = "%PDF-".toByteArray(Charsets.US_ASCII)
        val UUID_PATTERN = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        val UNSAFE_CHARS = Regex("[^\\p{L}\\p{N} _-]+")
    }
}
