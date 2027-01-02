package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.PersonDistinctPair
import com.eolentislabs.eolent.parties.domain.RelationshipName
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/** Where a list page starts after: the creation time and id of the last item of the previous page (newest first). */
public data class ListPosition(
    val createdAt: Instant,
    val id: UUID,
)

/** A page of a list: [items], and whether more follow. */
public data class Page<T>(
    val items: List<T>,
    val hasMore: Boolean,
)

/**
 * The port every store has: `save` writes the changes of a loaded record back, `flush` sends what was written to the
 * database now (where the order of statements matters). Every read and write happens in the current tenant.
 */
public interface UnitStore {
    public fun flush()
}

public interface CompanyStore : UnitStore {
    public fun find(id: UUID): Company?

    public fun findMany(ids: Collection<UUID>): List<Company>

    /**
     * Companies of the tenant that are not erased and match [text] (name, registration and tax number, the latter with or
     * without its country prefix, further numbers, e-mail), by name. With [duplicateTaxNumber], only those whose tax
     * number has the comparison form of another company's (PRD C6).
     */
    public fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
    ): List<Company>

    public fun findByRegistrationNumber(
        country: String,
        number: String,
        except: UUID?,
    ): UUID?

    public fun findByTaxNumber(
        country: String,
        number: String,
        except: UUID?,
    ): UUID?

    /**
     * Another company whose tax number has this comparison form (PRD C6): the one that holds the number when there is
     * one, otherwise the oldest.
     */
    public fun findByTaxKey(
        taxKey: String,
        except: UUID?,
    ): UUID?

    /** Whether another company holds the number with this comparison form (PRD C6). */
    public fun isTaxClaimed(
        taxKey: String,
        except: UUID,
    ): Boolean

    /** Another company with a further number of type `vat` whose comparison form this is (PRD C6, C8). */
    public fun findByVatKey(
        valueKey: String,
        except: UUID,
    ): UUID?

    /** The company that has another further number with this scope (type and country) and comparison form (PRD C8). */
    public fun findByNumber(
        uniqueScope: String,
        valueKey: String,
        exceptNumberId: UUID,
    ): UUID?

    public fun findByPerson(
        personId: UUID,
        except: UUID?,
    ): UUID?

    public fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
        search: String? = null,
    ): Page<Company>

    public fun count(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
        search: String? = null,
    ): Long

    public fun add(company: Company)

    /** Writes the company, its addresses and further numbers (added ones inserted, removed ones deleted). */
    public fun save(company: Company)
}

public interface PersonStore : UnitStore {
    public fun find(id: UUID): Person?

    public fun findMany(ids: Collection<UUID>): List<Person>

    public fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<Person>

    public fun findByEmail(
        email: String,
        except: UUID?,
    ): UUID?

    /** The people who have one of these e-mail addresses (stored form: trimmed, lower case), each with the address. */
    public fun findByEmails(emails: Collection<String>): List<Pair<String, UUID>>

    /** People that are not erased and have this name key. */
    public fun findNamesakes(
        nameKey: String,
        except: UUID?,
    ): List<Person>

    /** The ids of the people confirmed as different humans from [personId]. */
    public fun distinctIds(personId: UUID): List<UUID>

    public fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        search: String? = null,
    ): Page<Person>

    public fun count(
        includeDeactivated: Boolean,
        search: String? = null,
    ): Long

    public fun findLinkedCompany(personId: UUID): UUID?

    /** The linked company (PRD C4) of each of these people that has one, by person id: one query for a page of a list. */
    public fun findLinkedCompanies(personIds: Collection<UUID>): Map<UUID, UUID>

    public fun add(person: Person)

    public fun save(person: Person)

    public fun addPair(pair: PersonDistinctPair)
}

/** The filters of the membership list; [asOf] is the day the memberships must be in force on, null for the whole history. */
public data class MembershipFilter(
    val companyId: UUID?,
    val personId: UUID?,
    val relationshipNameId: UUID?,
    val asOf: LocalDate?,
)

public interface MembershipStore : UnitStore {
    public fun find(id: UUID): Membership?

    public fun findMany(ids: Collection<UUID>): List<Membership>

    public fun listForCompany(companyId: UUID): List<Membership>

    public fun listForPerson(personId: UUID): List<Membership>

    /** A membership of the same person, company and relationship name that shares a day with the period (the oldest). */
    public fun findOverlapping(
        companyId: UUID,
        personId: UUID,
        relationshipNameId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ): Membership?

    /** Memberships of other, not erased people with the same name key in the same role and company that share a day with the period. */
    public fun findNamesakeOverlaps(
        companyId: UUID,
        relationshipNameId: UUID,
        nameKey: String,
        personId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ): List<Membership>

    public fun subordinatesOf(managerId: UUID): List<Membership>

    public fun list(
        limit: Int,
        after: ListPosition?,
        filter: MembershipFilter,
    ): Page<Membership>

    public fun count(filter: MembershipFilter): Long

    public fun add(membership: Membership)

    public fun save(membership: Membership)
}

public interface RelationshipNameStore : UnitStore {
    public fun find(id: UUID): RelationshipName?

    public fun findMany(ids: Collection<UUID>): List<RelationshipName>

    public fun list(includeDeactivated: Boolean): List<RelationshipName>

    public fun findByCode(code: String): UUID?

    public fun count(): Long

    public fun add(name: RelationshipName)

    /** Writes the name and its texts (added, changed and removed languages). */
    public fun save(name: RelationshipName)
}

/** What erasure and the migration check keep and remove (PRD D3, G3). */
public interface ErasureStore : UnitStore {
    public fun addTombstone(
        entityType: String,
        keyHash: String,
        erasedAt: Instant,
    )

    public fun hasTombstone(
        entityType: String,
        keyHash: String,
    ): Boolean

    /** Removes the pairs that hold this person, in either place, and returns how many rows that were (PRD D3). */
    public fun removePairsOf(personId: UUID): Int
}

/** Legacy identifiers by entity type (PRD G1). */
public interface LegacyStore {
    public fun find(
        entityType: String,
        legacyId: String,
    ): UUID?

    /**
     * The legacy identifier of a record, null when it has none, [RECORD_MISSING] when there is no such record, [RECORD_ERASED] when
     * it is erased.
     */
    public fun get(
        entityType: String,
        id: UUID,
    ): String?

    public fun set(
        entityType: String,
        id: UUID,
        legacyId: String,
    )

    public companion object {
        public const val RECORD_MISSING: String = "\u0000missing"
        public const val RECORD_ERASED: String = "\u0000erased"
    }
}

/** The hash a tombstone keeps of a legacy identifier (an HMAC with an installation secret). */
public fun interface LegacyKeyHasher {
    public fun hash(
        entityType: String,
        legacyId: String,
    ): String
}

/** Who may confirm that namesakes are different humans: the id of the confirming user, or null when the caller may not. */
public fun interface DistinctConfirmer {
    public fun confirmer(): UUID?
}

/** Who may link a company to a person (PRD C7): the caller needs `Parties.People.Read` besides the company operation's permission. */
public fun interface PersonLinkGuard {
    /** Throws `403 Eolent.Forbidden` unless the caller may read people. */
    public fun require()
}

/** Refuses a migration call unless the caller holds `Parties.Migration.Resolve`. */
public fun interface MigrationGuard {
    public fun require()
}
