package vn.edu.actvn.kstudy.api.device

import jakarta.validation.Valid
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import vn.edu.actvn.kstudy.api.device.dto.AdminDeviceResponse
import vn.edu.actvn.kstudy.api.device.dto.DeviceResponse
import vn.edu.actvn.kstudy.api.device.dto.RegisterDeviceRequest
import vn.edu.actvn.kstudy.api.security.AuthUser

@RestController
@RequestMapping("/api/devices")
@PreAuthorize("hasRole('STUDENT')")
class DeviceController(private val deviceService: DeviceService) {
    @PostMapping
    fun register(user: AuthUser, @Valid @RequestBody req: RegisterDeviceRequest): DeviceResponse =
        deviceService.register(user, req)

    @GetMapping("/me")
    fun mine(user: AuthUser): List<DeviceResponse> = deviceService.mine(user)
}

@RestController
@RequestMapping("/api/admin/devices")
@PreAuthorize("hasRole('ADMIN')")
class AdminDeviceController(private val deviceService: DeviceService) {
    @GetMapping("/pending")
    fun pending(): List<AdminDeviceResponse> = deviceService.pending()

    @PostMapping("/{id}/approve")
    fun approve(@PathVariable id: Long): AdminDeviceResponse = deviceService.approve(id)

    @PostMapping("/{id}/revoke")
    fun revoke(@PathVariable id: Long): AdminDeviceResponse = deviceService.revoke(id)
}

// Thiết bị của MỘT tài khoản cho màn admin (xem DeviceService.forUser)
@RestController
@RequestMapping("/api/admin/users")
@PreAuthorize("hasRole('ADMIN')")
class AdminUserDeviceController(private val deviceService: DeviceService) {
    @GetMapping("/{id}/devices")
    fun devices(@PathVariable id: Long): List<AdminDeviceResponse> = deviceService.forUser(id)
}
