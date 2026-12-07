package vn.edu.actvn.kstudy.api.user.dto

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import java.time.LocalDate
import kotlin.reflect.KClass

// Ngày sinh: trong quá khứ và sau 1900-01-01 (null hợp lệ: trường tùy chọn)
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY_GETTER, AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [BirthDateValidator::class])
annotation class BirthDate(
    val message: String = "Ngày sinh phải trong quá khứ và sau 01/01/1900",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class BirthDateValidator : ConstraintValidator<BirthDate, LocalDate?> {
    override fun isValid(value: LocalDate?, context: ConstraintValidatorContext): Boolean =
        value == null || (value.isAfter(MIN) && value.isBefore(LocalDate.now()))

    private companion object {
        val MIN: LocalDate = LocalDate.of(1900, 1, 1)
    }
}
