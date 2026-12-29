package com.eolentislabs.eolent.parties.contracts

import java.time.LocalDate
import java.util.UUID

/** An address of a company, as other modules see it. */
public data class AddressInfo(
    val id: UUID,
    val type: String,
    val line1: String,
    val line2: String?,
    val city: String,
    val postalCode: String?,
    val region: String?,
    val country: String,
    val isPrimary: Boolean,
)

/** A further registration number of a company, as other modules see it (PRD C8). */
public data class CompanyNumberInfo(
    val id: UUID,
    /** `vat`, `tax`, `eori`, `lei`, `gln`, `dataBox` or `other`. */
    val type: String,
    /** The number, without spaces and separators. */
    val value: String,
    /** ISO 3166-1 alpha-2; null for `lei` and `gln`. */
    val country: String?,
    /** What a number of type `other` is called. */
    val label: String?,
)

/** A company, as other modules see it: never the legacy identifier, the phone or the note. */
public data class CompanyInfo(
    val id: UUID,
    val name: String,
    val kind: String,
    val registrationNumber: String?,
    val taxNumber: String?,
    val country: String?,
    val email: String?,
    val language: String?,
    val status: String,
    val isErased: Boolean,
    val primaryAddress: AddressInfo?,
    val otherAddresses: List<AddressInfo>,
    /** The further registration numbers (PRD C8), in the order they were added. */
    val numbers: List<CompanyNumberInfo> = emptyList(),
)

/**
 * What other modules may ask Parties about companies, in the current tenant (PRD section 6). Results of a bulk call are in no
 * particular order.
 */
public interface CompanyLookup {
    public fun get(id: UUID): CompanyInfo?

    /** At most [MAX_ITEMS] ids; the companies that exist. */
    public fun getMany(ids: Collection<UUID>): List<CompanyInfo>

    /**
     * Companies whose name, registration number, tax number (with or without its country prefix), further number or
     * e-mail matches [text]; erased ones never.
     */
    public fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<CompanyInfo>

    public companion object {
        public const val MAX_ITEMS: Int = 200
    }
}

/** A person, as other modules see it. */
public data class PersonInfo(
    val id: UUID,
    val firstName: String,
    val lastName: String,
    val title: String?,
    val email: String?,
    val language: String?,
    val status: String,
    val isErased: Boolean,
)

/** What other modules may ask Parties about people, in the current tenant. */
public interface PersonLookup {
    public fun get(id: UUID): PersonInfo?

    public fun getMany(ids: Collection<UUID>): List<PersonInfo>

    public fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<PersonInfo>

    public companion object {
        public const val MAX_ITEMS: Int = 200
    }
}

/** A membership, as other modules see it, with the code of its relationship name. */
public data class MembershipInfo(
    val id: UUID,
    val companyId: UUID,
    val personId: UUID,
    val relationshipCode: String,
    val position: String?,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    val reportsToMembershipId: UUID?,
)

/** What other modules may ask Parties about memberships. */
public interface MembershipLookup {
    /** The memberships of a company in force on [asOf] (today when null), at most [MAX_ITEMS]. */
    public fun getForCompany(
        companyId: UUID,
        asOf: LocalDate? = null,
    ): List<MembershipInfo>

    public fun getForPerson(
        personId: UUID,
        asOf: LocalDate? = null,
    ): List<MembershipInfo>

    public companion object {
        public const val MAX_ITEMS: Int = 200
    }
}

/** The result of looking up a legacy identifier: the id, [wasErased] when its record was erased (never loaded again), or neither. */
public data class LegacyResolution(
    val id: UUID?,
    val wasErased: Boolean,
) {
    public companion object {
        public val NOT_FOUND: LegacyResolution = LegacyResolution(null, false)
    }
}

/** What a data migration may do with legacy identifiers (PRD G1 to G3); needs the host permission `Parties.Migration.Resolve`. */
public interface PartiesMigration {
    public fun resolve(
        entityType: String,
        legacyId: String,
    ): LegacyResolution

    public fun attachLegacyId(
        entityType: String,
        id: UUID,
        legacyId: String,
    )
}
