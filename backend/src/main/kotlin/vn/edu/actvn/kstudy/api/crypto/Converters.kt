package vn.edu.actvn.kstudy.api.crypto

import jakarta.persistence.AttributeConverter
import jakarta.persistence.Converter
import org.springframework.stereotype.Component
import java.time.LocalDate
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// Gắn lên cột của entity bằng @Convert(converter = ...): Hibernate tự mã hóa khi ghi, giải mã khi đọc.
// Code nghiệp vụ chỉ làm việc với dữ liệu rõ, database chỉ thấy ciphertext.
@Component
@Converter
class EncryptedStringConverter(private val crypto: CryptoService) : AttributeConverter<String?, String?> {
    override fun convertToDatabaseColumn(attribute: String?): String? = attribute?.let(crypto::encrypt)
    override fun convertToEntityAttribute(dbData: String?): String? = dbData?.let(crypto::decrypt)
}

// Ngày sinh: lưu dạng chuỗi ISO yyyy-MM-dd đã mã hóa AES-256-GCM
@Component
@Converter
class EncryptedLocalDateConverter(private val crypto: CryptoService) : AttributeConverter<LocalDate?, String?> {
    override fun convertToDatabaseColumn(attribute: LocalDate?): String? = attribute?.let { crypto.encrypt(it.toString()) }
    override fun convertToEntityAttribute(dbData: String?): LocalDate? = dbData?.let { LocalDate.parse(crypto.decrypt(it)) }
}

data class GeoPoint(val latitude: Double, val longitude: Double) {
    // Khoảng cách theo công thức Haversine, đơn vị mét
    fun distanceMetersTo(other: GeoPoint): Double {
        val dLat = Math.toRadians(other.latitude - latitude)
        val dLng = Math.toRadians(other.longitude - longitude)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(other.latitude)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a))
    }

    private companion object {
        const val EARTH_RADIUS_METERS = 6_371_000.0
    }
}

@Component
@Converter
class EncryptedGeoPointConverter(private val crypto: CryptoService) : AttributeConverter<GeoPoint?, String?> {
    override fun convertToDatabaseColumn(attribute: GeoPoint?): String? =
        attribute?.let { crypto.encrypt(String.format(Locale.ROOT, "%.7f,%.7f", it.latitude, it.longitude)) }

    override fun convertToEntityAttribute(dbData: String?): GeoPoint? =
        dbData?.let { crypto.decrypt(it).split(',').let { (lat, lng) -> GeoPoint(lat.toDouble(), lng.toDouble()) } }
}
