package com.eolentislabs.eolent.parties.contracts

import java.time.LocalDate
import java.util.UUID

/** The facts for a new person (PRD K5). The rules are those of the HTTP operation that creates a person. */
public data class NewPerson(
    val firstName: String?,
    val lastName: String?,
    val title: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    /** Confirms that a namesake is a different human; it works only when the current principal may confirm (P3). */
    val confirmDistinct: Boolean = false,
)

/** The facts for a new company (PRD K5). The rules are those of the HTTP operation that creates a company. */
public data class NewCompany(
    val name: String?,
    /** `legalEntity` or `naturalPerson`. */
    val kind: String?,
    val registrationNumber: String? = null,
    val taxNumber: String? = null,
    val country: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    /**
     * The person who is the same human, only for the kind `naturalPerson` (C4, C7); it works only when the current
     * principal holds `Parties.People.Read`.
     */
    val personId: UUID? = null,
    /** The name the company does business under. */
    val tradeName: String? = null,
    /** The tax regime, free text. */
    val taxRegime: String? = null,
    /** The state registration, free text. */
    val stateRegistration: String? = null,
)

/** The facts for a new membership (PRD K5). The rules are those of the HTTP operation that creates a membership. */
public data class NewMembership(
    val companyId: UUID,
    val personId: UUID,
    /** The code of the relationship name, for example `contact`. */
    val relationshipCode: String,
    val validFrom: LocalDate,
    val position: String? = null,
    val validTo: LocalDate? = null,
    val reportsToMembershipId: UUID? = null,
)

/**
 * What another module uses to create parties as part of its own work (PRD K5), for example a CRM converting a lead. Each
 * create applies the rules of the HTTP operation of the same name, for the current principal and tenant, and announces
 * and audits the same way. The calling module checks its own permission first. Nothing here is reachable over HTTP.
 *
 * A create is idempotent by the id the caller chooses (PRD K6): the caller derives the id from its own data, so a repeat
 * after a crash finds the record. When the current tenant already has a record of that kind with the id, it is returned
 * unchanged and nothing is written, announced or audited, whatever the other arguments are. The nil id is refused.
 *
 * Each create is its own unit of work and commits by itself (PRD K7): do not call it inside another unit of work, and
 * finish a half-done sequence by repeating it.
 */
public interface PartyWriter {
    /** Creates a person with this id, or returns the one that has it. */
    public fun createPerson(
        id: UUID,
        person: NewPerson,
    ): PersonInfo

    /** Creates a company with this id, or returns the one that has it. */
    public fun createCompany(
        id: UUID,
        company: NewCompany,
    ): CompanyInfo

    /** Creates a membership with this id, or returns the one that has it. */
    public fun createMembership(
        id: UUID,
        membership: NewMembership,
    ): MembershipInfo
}
