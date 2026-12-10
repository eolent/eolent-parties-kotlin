package com.eolentislabs.eolent.parties.domain

import java.time.Instant
import java.util.UUID

/**
 * A real human being, kept once (PRD P1). A person is not owned by a company: the same person can be linked to many through
 * memberships.
 */
public class Person(
    public val id: UUID,
    public val createdAt: Instant,
) {
    public var firstName: String = ""
    public var lastName: String = ""
    public var title: String? = null

    /** Lower case. Unique within the tenant when given (PRD P3). */
    public var email: String? = null
    public var phone: String? = null
    public var language: String? = null
    public var note: String? = null

    /**
     * The normalised full name ([PartyText.nameKey]): what the namesake checks compare. For an erased person it holds the record's
     * own placeholder, so it never matches another.
     */
    public var nameKey: String = ""
    public var status: String = PartyStatuses.ACTIVE
    public var erasedAt: Instant? = null
    public var legacyId: String? = null
    public var version: String = ""
    public var updatedAt: Instant = createdAt

    public val isErased: Boolean get() = erasedAt != null
    public val isActive: Boolean get() = status == PartyStatuses.ACTIVE
}

/**
 * Two people whom a user confirmed to be different humans although they share a name (PRD P3). A pair is stored in both
 * directions, so no ordering of identifiers is needed and a lookup by either person finds it.
 */
public data class PersonDistinctPair(
    public val personAId: UUID,
    public val personBId: UUID,
    /** The user who confirmed it (no foreign key: users belong to another module). */
    public val confirmedBy: UUID,
    public val confirmedAt: Instant,
)
