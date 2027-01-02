package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.loading.LoadErasure
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.LegacyEntityTypes
import com.eolentislabs.eolent.parties.domain.PartyStatuses
import com.eolentislabs.eolent.parties.domain.Person
import java.time.Clock
import java.time.Instant
import java.util.UUID

/** The data of the erasure events (`parties.company.erased`, `parties.person.erased`). */
public data class ErasedEventData(
    val id: UUID,
)

/**
 * Erasure for a data-protection request (PRD D3): personal facts become placeholders, the id and the memberships stay,
 * a legacy identifier leaves a keyed hash behind (a tombstone). A company of kind naturalPerson and its person are one
 * human and go together. The position of an erased person's memberships is cleared (PRD D6).
 */
public class ErasureService(
    private val companies: CompanyStore,
    private val people: PersonStore,
    private val erasure: ErasureStore,
    private val hasher: LegacyKeyHasher,
    private val unit: UnitOfWork,
    private val clock: Clock,
    private val memberships: MembershipStore,
    audit: AuditTrail? = null,
    /** Keeps what a load wrote from coming back; null in an application without the kernel's load tables. */
    private val loads: LoadErasure? = null,
) {
    private val audit = PartiesAudit(audit)

    public fun eraseCompany(
        id: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = companies.find(id) ?: notFound()
            precondition(company)
            erase(outbox, company, company.personId?.let(people::find))
            company
        }

    public fun erasePerson(
        id: UUID,
        precondition: (Person) -> Unit,
    ): Person =
        PartiesTransactions.run(unit) { outbox ->
            val person = people.find(id) ?: notFound()
            precondition(person)
            erase(outbox, people.findLinkedCompany(person.id)?.let(companies::find), person)
            person
        }

    // Both records of one human are handled here, each at most once, and the link is nulled last: the pair never recurses.
    private fun erase(
        outbox: Outbox,
        company: Company?,
        person: Person?,
    ) {
        val now = clock.instant()
        if (company != null && !company.isErased) {
            val before = PartiesAudit.snapshot(company)
            tombstone(LegacyEntityTypes.COMPANY, company.legacyId, now)
            company.name = "Erased company " + short(company.id)
            company.registrationNumber = null
            company.taxNumber = null
            company.taxKey = null
            company.taxClaim = null
            company.tradeName = null
            company.taxRegime = null
            company.stateRegistration = null
            company.email = null
            company.phone = null
            company.language = null
            company.note = null
            company.legacyId = null
            forgetLoaded(company)
            // Each removed address and number is in the log as a delete, without its values (PRD D3).
            company.addresses.forEach {
                audit.change(outbox, "CompanyAddress", AuditKind.DELETE, it.id, PartiesAudit.snapshot(it), null)
            }
            company.addresses.clear()
            company.numbers.forEach {
                audit.change(outbox, "CompanyNumber", AuditKind.DELETE, it.id, PartiesAudit.snapshot(it), null)
            }
            company.numbers.clear()
            company.status = PartyStatuses.DEACTIVATED
            company.erasedAt = now
            company.updatedAt = now
            company.version = newVersion()
            outbox.publish(COMPANY_ERASED, ErasedEventData(company.id), company.id.toString())
            audit.change(
                outbox,
                "Company",
                AuditKind.UPDATE,
                company.id,
                before,
                PartiesAudit.snapshot(company),
            )
        }
        if (person != null && !person.isErased) {
            val before = PartiesAudit.snapshot(person)
            tombstone(LegacyEntityTypes.PERSON, person.legacyId, now)
            person.firstName = "Erased"
            person.lastName = "person " + short(person.id)
            person.title = null
            person.email = null
            person.phone = null
            person.language = null
            person.note = null
            person.legacyId = null
            forgetLoaded("Parties.Person", person.id)
            person.nameKey = "erased-" + person.id.toString().replace("-", "")
            person.status = PartyStatuses.DEACTIVATED
            person.erasedAt = now
            person.updatedAt = now
            person.version = newVersion()
            repeat(erasure.removePairsOf(person.id)) { audit.pairRemoved(outbox) }
            clearPositions(outbox, person.id, now)
            outbox.publish(PERSON_ERASED, ErasedEventData(person.id), person.id.toString())
            audit.change(
                outbox,
                "Person",
                AuditKind.UPDATE,
                person.id,
                before,
                PartiesAudit.snapshot(person),
            )
        }
        if (company != null && company.isErased && company.personId != null && person != null && person.isErased) {
            company.personId = null
        }
        // The person is saved before the company: the company points at the person.
        if (person != null) people.save(person)
        if (company != null) companies.save(company)
    }

    // D6: the free text of a position is about the person. The membership, its name, period and manager stay.
    private fun clearPositions(
        outbox: Outbox,
        personId: UUID,
        now: Instant,
    ) {
        for (membership in memberships.listForPerson(personId).filter { it.position != null }) {
            val before = PartiesAudit.snapshot(membership)
            membership.position = null
            membership.updatedAt = now
            membership.version = newVersion()
            memberships.save(membership)
            outbox.publish(
                MembershipService.UPDATED,
                MembershipEventData(membership.id, membership.companyId, membership.personId),
                membership.id.toString(),
            )
            audit.change(outbox, "Membership", AuditKind.UPDATE, membership.id, before, PartiesAudit.snapshot(membership))
        }
    }

    // What a load wrote from an old record is never loaded again after its erasure (hub spec/load.md section 9.3).
    private fun forgetLoaded(
        entity: String,
        id: UUID,
    ) {
        loads?.forget(entity, id)
    }

    private fun forgetLoaded(company: Company) {
        forgetLoaded("Parties.Company", company.id)
        company.addresses.forEach { forgetLoaded("Parties.CompanyAddress", it.id) }
    }

    private fun tombstone(
        entityType: String,
        legacyId: String?,
        now: Instant,
    ) {
        if (!legacyId.isNullOrEmpty()) erasure.addTombstone(entityType, hasher.hash(entityType, legacyId), now)
    }

    private fun short(id: UUID): String = id.toString().replace("-", "").takeLast(SHORT)

    public companion object {
        public const val COMPANY_ERASED: String = "parties.company.erased"
        public const val PERSON_ERASED: String = "parties.person.erased"
        private const val SHORT = 12
    }
}
