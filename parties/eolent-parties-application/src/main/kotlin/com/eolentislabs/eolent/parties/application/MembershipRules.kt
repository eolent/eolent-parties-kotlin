package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.parties.domain.Membership
import java.time.LocalDate
import java.time.format.DateTimeParseException
import java.util.UUID

/** What a client sends to link a person to a company (PRD M1). */
public data class CreateMembership(
    val companyId: UUID?,
    val personId: UUID?,
    val relationshipNameId: UUID?,
    val validFrom: LocalDate?,
    val position: String? = null,
    val validTo: LocalDate? = null,
    val reportsToMembershipId: UUID? = null,
) {
    internal fun validate() {
        val v = Violations()
        listOf("companyId" to companyId, "personId" to personId, "relationshipNameId" to relationshipNameId, "validFrom" to validFrom)
            .forEach { (field, value) -> if (value == null) v.add(Refusals.item(PlatformErrors.Items.REQUIRED, field)) }
        v.tooLong("position", position, POSITION)
        if (validTo != null && validFrom != null && validTo < validFrom) v.invalid("validTo")
        if (reportsToMembershipId == UUID(0, 0)) v.invalid("reportsToMembershipId")
        v.throwIfAny()
    }

    internal companion object {
        const val POSITION = 100
    }
}

/** What a client sends to end a membership: the last day. */
public data class EndMembership(
    val validTo: LocalDate?,
)

/**
 * The fields of a membership that can change after it was created; the person, the company and the relationship name cannot (end it
 * and create another).
 */
internal class MembershipDraft(
    val position: String?,
    val validFrom: String?,
    val reportsToMembershipId: String?,
) {
    val parsedValidFrom: LocalDate get() = LocalDate.parse(validFrom!!)
    val parsedReportsTo: UUID? get() = reportsToMembershipId?.let(::parseId)

    fun validate() {
        val v = Violations()
        v.tooLong("position", position, CreateMembership.POSITION)
        if (v.required("validFrom", validFrom)) {
            v.check("validFrom", validFrom!!.let { runCatching { LocalDate.parse(it) }.getOrNull() } != null)
        }
        v.check("reportsToMembershipId", reportsToMembershipId == null || parseId(reportsToMembershipId) != null)
        v.throwIfAny()
    }

    companion object {
        val PATCH_NAMES = listOf("position", "validFrom", "reportsToMembershipId")

        fun from(
            membership: Membership,
            patch: MergePatch,
        ) = MembershipDraft(
            patch.apply("position", membership.position),
            patch.apply("validFrom", membership.validFrom.toString()),
            patch.apply("reportsToMembershipId", membership.reportsToMembershipId?.toString()),
        )
    }
}

/** What a client sends to add a relationship name (PRD R1): a code and a display name per language. */
public data class CreateRelationshipName(
    val code: String?,
    val texts: Map<String, String>?,
) {
    internal fun validate() {
        val v = Violations()
        if (v.required("code", code)) {
            v.tooLong("code", code, CODE)
            v.check("code", CODE_PATTERN.matches(code!!))
        }
        val given = texts
        if (given.isNullOrEmpty()) {
            v.add(Refusals.item(PlatformErrors.Items.REQUIRED, "texts"))
        } else {
            val ok =
                given.all { (language, text) ->
                    language.isNotBlank() && language.length <= LANGUAGE && text.isNotBlank() &&
                        text.length <= TEXT
                }
            v.check("texts", ok)
            v.check(
                "texts",
                given.keys
                    .map { it.trim().lowercase() }
                    .distinct()
                    .size == given.size,
            )
        }
        v.throwIfAny()
    }

    internal companion object {
        const val CODE = 50
        const val LANGUAGE = 10
        const val TEXT = 100
        val CODE_PATTERN = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    }
}

internal fun parseDay(text: String): LocalDate? =
    try {
        LocalDate.parse(text)
    } catch (_: DateTimeParseException) {
        null
    }
