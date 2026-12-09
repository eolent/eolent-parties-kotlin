package com.eolentislabs.eolent.parties.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** A name for how a person relates to a company (PRD R1). A name that a membership uses is never removed, only deactivated. */
public class RelationshipName(
    public val id: UUID,
    public val createdAt: Instant,
) {
    /** The code: stable, used by other systems; up to 50 characters, lower case letters, digits and dashes. */
    public var code: String = ""
    public var isActive: Boolean = true
    public var legacyId: String? = null
    public var version: String = ""
    public var updatedAt: Instant = createdAt

    /** The display names, by language (lower case tag). */
    public val texts: MutableMap<String, String> = linkedMapOf()
}

/**
 * The link between one person and one company with a relationship name, a period and, optionally, the membership of the
 * same company that this one reports to (PRD M1 to M7). A membership ends, it is not deleted.
 */
public class Membership(
    public val id: UUID,
    public val companyId: UUID,
    public val personId: UUID,
    public val relationshipNameId: UUID,
    public val createdAt: Instant,
) {
    public var position: String? = null
    public var validFrom: LocalDate = LocalDate.EPOCH

    /** The last day, or null while the membership goes on. */
    public var validTo: LocalDate? = null
    public var reportsToMembershipId: UUID? = null
    public var legacyId: String? = null
    public var version: String = ""
    public var updatedAt: Instant = createdAt

    /** Whether the membership is in force on a day. */
    public fun isCurrentOn(day: LocalDate): Boolean = validFrom <= day && (validTo == null || day <= validTo!!)

    /** Whether the period shares a day with the period from [from] to [to] (null: no end). */
    public fun overlaps(
        from: LocalDate,
        to: LocalDate?,
    ): Boolean = validFrom <= (to ?: LocalDate.MAX) && from <= (validTo ?: LocalDate.MAX)
}
