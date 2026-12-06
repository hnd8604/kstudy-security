package vn.edu.actvn.kstudy.api.device.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import vn.edu.actvn.kstudy.api.common.TextPatterns
import vn.edu.actvn.kstudy.api.device.Device
import vn.edu.actvn.kstudy.api.device.DeviceStatus
import java.time.Instant

data class RegisterDeviceRequest(
    @field:NotBlank @field:Size(max = 500)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val publicKey: String,
    @field:NotBlank @field:Size(max = 100)
    @field:Pattern(regexp = TextPatterns.SINGLE_LINE, message = TextPatterns.SINGLE_LINE_MESSAGE)
    val name: String,
)

data class DeviceResponse(val id: Long, val userId: Long, val name: String, val status: DeviceStatus, val createdAt: Instant) {
    companion object {
        fun from(d: Device) = DeviceResponse(d.id!!, d.userId, d.name, d.status, d.createdAt)
    }
}
