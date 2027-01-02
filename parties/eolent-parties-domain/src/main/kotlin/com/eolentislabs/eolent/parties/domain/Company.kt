package com.eolentislabs.eolent.parties.domain

import java.time.Instant
import java.util.UUID

/**
 * A legal entity that can be a customer, a seller, a supplier or a partner (PRD C1). The same record type serves both
 * kinds, so every module that points at a "customer" points at a company. [version] is what the API shows as its ETag.
 */
public class Company(
    public val id: UUID,
    public val createdAt: Instant,
) {
    public var kind: String = CompanyKinds.LEGAL_ENTITY
    public var name: String = ""

    /** The registration number, stored without spaces and separators ([PartyText.number]). */
    public var registrationNumber: String? = null
    public var taxNumber: String? = null

    /** The comparison form of [taxNumber] ([PartyText.taxKey], PRD C6). Internal: not in the API, the lookups or the events. */
    public var taxKey: String? = null

    /**
     * Equal to [taxKey] on the company that holds the number, null on a duplicate that existed before C6. A unique index
     * over it keeps one holder per tenant. Internal.
     */
    public var taxClaim: String? = null

    /** ISO 3166-1 alpha-2, upper case. Required when a number is given: a number is unique per country. */
    public var country: String? = null
    public var email: String? = null
    public var phone: String? = null
    public var language: String? = null
    public var note: String? = null

    /** The person who is the same human, for a company of kind naturalPerson (PRD C4). */
    public var personId: UUID? = null

    /** The name the company does business under, when it differs from the name (PRD C1). */
    public var tradeName: String? = null

    /** The tax regime, free text: the regimes differ from country to country (PRD C1). */
    public var taxRegime: String? = null

    /** The number of a registration with a state or region, kept as typed and not unique (PRD C1). */
    public var stateRegistration: String? = null
    public var status: String = PartyStatuses.ACTIVE
    public var erasedAt: Instant? = null

    /** The identifier in the system the record came from (PRD G1). Internal: never in the API and never in the lookup results. */
    public var legacyId: String? = null
    public var version: String = ""
    public var updatedAt: Instant = createdAt
    public val addresses: MutableList<CompanyAddress> = mutableListOf()

    /** The further registration numbers (PRD C8). */
    public val numbers: MutableList<CompanyNumber> = mutableListOf()

    public val isErased: Boolean get() = erasedAt != null
    public val isActive: Boolean get() = status == PartyStatuses.ACTIVE
    public val primaryAddress: CompanyAddress? get() = addresses.firstOrNull { it.isPrimary }
}

/** An address of a company (PRD C2). */
public class CompanyAddress(
    public val id: UUID,
    public val companyId: UUID,
    public val createdAt: Instant,
) {
    public var type: String = AddressTypes.OTHER
    public var line1: String = ""
    public var line2: String? = null
    public var city: String = ""
    public var postalCode: String? = null
    public var region: String? = null
    public var country: String = ""
    public var isPrimary: Boolean = false
}
