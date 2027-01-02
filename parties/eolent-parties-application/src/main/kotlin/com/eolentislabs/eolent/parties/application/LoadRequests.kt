package com.eolentislabs.eolent.parties.application

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A company of the old system as a load writes it (PRD G4). The address, when any part of it is given, becomes the primary
 * registered office.
 */
public data class LoadCompany(
    val name: String?,
    val kind: String? = null,
    val registrationNumber: String? = null,
    val taxNumber: String? = null,
    val country: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    val personId: UUID? = null,
    val addressLine1: String? = null,
    val addressLine2: String? = null,
    val addressCity: String? = null,
    val addressPostalCode: String? = null,
    val addressRegion: String? = null,
    val addressCountry: String? = null,
    val deactivated: Boolean? = null,
    val createdAt: Instant? = null,
    val tradeName: String? = null,
    val taxRegime: String? = null,
    val stateRegistration: String? = null,
)

/** A further address of a loaded company. */
public data class LoadAddress(
    val companyId: UUID?,
    val line1: String?,
    val city: String?,
    val country: String?,
    val type: String? = null,
    val line2: String? = null,
    val postalCode: String? = null,
    val region: String? = null,
    val isPrimary: Boolean? = null,
    val createdAt: Instant? = null,
)

/** A person of the old system. */
public data class LoadPerson(
    val firstName: String?,
    val lastName: String?,
    val title: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    val deactivated: Boolean? = null,
    val createdAt: Instant? = null,
)

/** A relationship name of the old system that is not in the starting set, with its display name in one language. */
public data class LoadRelationshipName(
    val code: String?,
    val text: String?,
    val language: String? = null,
    val deactivated: Boolean? = null,
    val createdAt: Instant? = null,
)

/**
 * A membership of the old system. The relationship name is [relationshipNameId] (a loaded one) or [relationshipCode] (one
 * the tenant has, such as one of the starting set).
 */
public data class LoadMembership(
    val companyId: UUID?,
    val personId: UUID?,
    val validFrom: LocalDate?,
    val relationshipNameId: UUID? = null,
    val relationshipCode: String? = null,
    val position: String? = null,
    val validTo: LocalDate? = null,
    val reportsToMembershipId: UUID? = null,
    val createdAt: Instant? = null,
)
