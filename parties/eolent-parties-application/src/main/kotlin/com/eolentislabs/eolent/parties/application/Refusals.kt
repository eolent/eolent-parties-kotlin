package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.ErrorCode
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import java.util.UUID

/** The validation answers of the module: platform items for the shape of a value, `Parties.*` codes for its own rules. */
internal object Refusals {
    fun pointer(field: String?): ProblemLocation = if (field == null) ProblemLocation.Request else ProblemLocation.Pointer("/$field")

    fun item(
        code: ErrorCode,
        field: String? = null,
    ): ValidationItem = ValidationItem(code, pointer(field))

    fun item(
        code: String,
        field: String? = null,
    ): ValidationItem = item(ErrorCode(code), field)

    fun refuse(
        code: String,
        field: String? = null,
    ): Nothing = throw ValidationException(listOf(item(code, field)))

    /**
     * A duplicate: the code names the rule and [existingId] the record that holds the value. The kernel's validation items
     * carry no named arguments yet, so the id is not in the response; it is passed here so that is a change in this one place.
     */
    @Suppress("UNUSED_PARAMETER")
    fun duplicate(
        code: String,
        field: String,
        existingId: UUID?,
    ): ValidationItem = item(code, field)

    fun invalid(field: String): Nothing = throw ValidationException(listOf(item(PlatformErrors.Items.INVALID, field)))
}

/** Collects the violations of a draft and refuses them together, as the platform's validation error. */
internal class Violations {
    private val items = mutableListOf<ValidationItem>()

    fun add(item: ValidationItem) {
        items += item
    }

    fun required(
        field: String,
        value: String?,
    ): Boolean {
        val missing = value.isNullOrBlank()
        if (missing) items += Refusals.item(PlatformErrors.Items.REQUIRED, field)
        return !missing
    }

    fun tooLong(
        field: String,
        value: String?,
        max: Int,
    ) {
        if (value != null && value.length > max) items += Refusals.item(PlatformErrors.Items.TOO_LONG, field)
    }

    fun invalid(field: String) {
        items += Refusals.item(PlatformErrors.Items.INVALID, field)
    }

    fun check(
        field: String,
        ok: Boolean,
    ) {
        if (!ok) invalid(field)
    }

    fun throwIfAny() {
        if (items.isNotEmpty()) throw ValidationException(items.toList())
    }
}
