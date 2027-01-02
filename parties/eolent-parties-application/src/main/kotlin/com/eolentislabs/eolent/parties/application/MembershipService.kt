package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.contracts.MembershipInfo
import com.eolentislabs.eolent.parties.contracts.MembershipLookup
import com.eolentislabs.eolent.parties.domain.Membership
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** The data of the membership events (`parties.membership.*`). */
public data class MembershipEventData(
    val membershipId: UUID,
    val companyId: UUID,
    val personId: UUID,
)

/** The use cases of memberships and the reporting hierarchy (PRD M1 to M7), and the membership lookup other modules use. */
public class MembershipService(
    private val store: MembershipStore,
    private val companies: CompanyStore,
    private val people: PersonStore,
    private val names: RelationshipNameStore,
    private val nameService: RelationshipNameService,
    private val unit: UnitOfWork,
    private val ids: IdGenerator,
    private val clock: Clock,
    audit: AuditTrail? = null,
) : MembershipLookup {
    private val audit = PartiesAudit(audit)

    /** Today, in UTC: the day a read without a day is about. */
    public fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneOffset.UTC)

    public fun create(request: CreateMembership): Membership =
        PartiesTransactions.run(unit) { outbox -> createIn(outbox, request, ids.next()) }

    // The create with an id the caller chose (PRD K6): a record of the current tenant with this id is returned as it is.
    internal fun createWithId(
        id: UUID,
        request: CreateMembership,
    ): Membership = PartiesTransactions.run(unit) { outbox -> store.find(id) ?: createIn(outbox, request, id) }

    internal fun find(id: UUID): Membership? = store.find(id)

    private fun createIn(
        outbox: Outbox,
        request: CreateMembership,
        id: UUID,
    ): Membership =
        run {
            request.validate()
            nameService.ensureStartingSet(outbox)
            val companyId = request.companyId!!
            val personId = request.personId!!
            val nameId = request.relationshipNameId!!
            val from = request.validFrom!!
            val company = companies.find(companyId)
            if (company == null || !company.isActive) {
                Refusals.refuse(
                    if (company ==
                        null
                    ) {
                        "Parties.Membership.CompanyNotFound"
                    } else {
                        "Parties.Membership.CompanyNotActive"
                    },
                    "companyId",
                )
            }
            val person = people.find(personId)
            if (person == null || !person.isActive) {
                Refusals.refuse(
                    if (person ==
                        null
                    ) {
                        "Parties.Membership.PersonNotFound"
                    } else {
                        "Parties.Membership.PersonNotActive"
                    },
                    "personId",
                )
            }
            val name = names.find(nameId)
            if (name == null || !name.isActive) {
                val code =
                    if (name ==
                        null
                    ) {
                        "Parties.Membership.RelationshipNameNotFound"
                    } else {
                        "Parties.Membership.RelationshipNameNotActive"
                    }
                Refusals.refuse(code, "relationshipNameId")
            }
            checkOverlaps(companyId, personId, nameId, person.nameKey, from, request.validTo, null)
            val membership = Membership(id, companyId, personId, nameId, clock.instant())
            membership.position =
                com.eolentislabs.eolent.parties.domain.PartyText
                    .clean(request.position)
            membership.validFrom = from
            membership.validTo = request.validTo
            request.reportsToMembershipId?.let {
                checkManager(membership, it)
                membership.reportsToMembershipId = it
            }
            membership.version = newVersion()
            store.add(membership)
            publish(outbox, CREATED, membership)
            audit.change(outbox, "Membership", AuditKind.CREATE, membership.id, null, PartiesAudit.snapshot(membership))
            membership
        }

    public fun getRequired(id: UUID): Membership = store.find(id) ?: notFound()

    public fun update(
        id: UUID,
        body: Any?,
        precondition: (Membership) -> Unit,
    ): Membership =
        PartiesTransactions.run(unit) { outbox ->
            val membership = getRequired(id).also(precondition)
            val patch = MergePatch.read(body, MembershipDraft.PATCH_NAMES)
            patch.throwIfInvalid()
            val draft = MembershipDraft.from(membership, patch)
            draft.validate()
            // D6: nothing is written about an erased person. Ending the membership and changing its manager still work.
            val position =
                com.eolentislabs.eolent.parties.domain.PartyText
                    .clean(draft.position)
            if (position != null && position != membership.position && people.find(membership.personId)?.isErased == true) {
                Refusals.refuse("Parties.Person.Erased", "position")
            }
            val from = draft.parsedValidFrom
            val end = membership.validTo
            if (end != null && end < from) Refusals.invalid("validFrom")
            if (from != membership.validFrom) {
                val key = people.find(membership.personId)?.nameKey
                checkOverlaps(
                    membership.companyId,
                    membership.personId,
                    membership.relationshipNameId,
                    key,
                    from,
                    membership.validTo,
                    membership.id,
                )
            }
            val manager = draft.parsedReportsTo
            if (manager != null && manager != membership.reportsToMembershipId) checkManager(membership, manager)
            val before = PartiesAudit.snapshot(membership)
            membership.position = position
            membership.validFrom = from
            membership.reportsToMembershipId = manager
            changed(outbox, membership, before, UPDATED)
            membership
        }

    /** Ends a membership on a day; refused while subordinates are still in force after that day. */
    public fun end(
        id: UUID,
        request: EndMembership,
        precondition: (Membership) -> Unit,
    ): Membership =
        PartiesTransactions.run(unit) { outbox ->
            val membership = getRequired(id).also(precondition)
            val end = request.validTo
            if (end == null || end < membership.validFrom) Refusals.invalid("validTo")
            // M6: an ended membership that is made to last longer must still end with its manager.
            // One that is still open gets shorter here, so any end is accepted: with a manager that ended before this
            // rule held, a true later date could not be written otherwise.
            val until = membership.validTo
            if (until != null && end > until) requireManagerLasts(membership.reportsToMembershipId, end, "validTo")
            val staying = store.subordinatesOf(membership.id).filter { it.validTo == null || it.validTo!! > end }
            if (staying.isNotEmpty()) {
                val item = Refusals.item("Parties.Membership.HasCurrentSubordinates", "validTo")
                val ids = staying.joinToString { it.id.toString() }
                throw ValidationException(listOf(item.copy(arguments = mapOf("subordinateIds" to ids))))
            }
            val before = PartiesAudit.snapshot(membership)
            membership.validTo = end
            changed(outbox, membership, before, ENDED)
            membership
        }

    /** Clears the last day of a membership again, when the rules of overlap still hold. */
    public fun reopen(
        id: UUID,
        precondition: (Membership) -> Unit,
    ): Membership =
        PartiesTransactions.run(unit) { outbox ->
            val membership = getRequired(id).also(precondition)
            if (membership.validTo != null) {
                val key = people.find(membership.personId)?.nameKey
                checkOverlaps(
                    membership.companyId,
                    membership.personId,
                    membership.relationshipNameId,
                    key,
                    membership.validFrom,
                    null,
                    membership.id,
                )
                requireManagerLasts(membership.reportsToMembershipId, null, "reportsToMembershipId")
                val before = PartiesAudit.snapshot(membership)
                membership.validTo = null
                changed(outbox, membership, before, UPDATED)
            }
            membership
        }

    public fun list(
        limit: Int,
        after: ListPosition?,
        filter: MembershipFilter,
    ): Page<Membership> = store.list(limit, after, filter)

    public fun count(filter: MembershipFilter): Long = store.count(filter)

    /** The memberships of a company: in force on [asOf] (today when null), or all of them with [history]; oldest first. */
    public fun hierarchy(
        companyId: UUID,
        asOf: LocalDate?,
        history: Boolean,
    ): List<Membership> {
        val day = asOf ?: today()
        return store.listForCompany(companyId).filter { history || it.isCurrentOn(day) }.sortedWith(order)
    }

    public fun directReports(
        manager: Membership,
        asOf: LocalDate?,
        history: Boolean,
    ): List<Membership> {
        val day = asOf ?: today()
        return store.subordinatesOf(manager.id).filter { history || it.isCurrentOn(day) }.sortedWith(order)
    }

    /** The managers above a membership, the nearest first. */
    public fun managerChain(membership: Membership): List<Membership> {
        val all = store.listForCompany(membership.companyId).associateBy { it.id }
        val chain = mutableListOf<Membership>()
        val seen = mutableSetOf(membership.id)
        var next = membership.reportsToMembershipId
        while (next != null && seen.add(next)) {
            val manager = all[next] ?: break
            chain += manager
            next = manager.reportsToMembershipId
        }
        return chain
    }

    override fun getForCompany(
        companyId: UUID,
        asOf: LocalDate?,
    ): List<MembershipInfo> = infos(hierarchy(companyId, asOf, false).take(MembershipLookup.MAX_ITEMS))

    override fun getForPerson(
        personId: UUID,
        asOf: LocalDate?,
    ): List<MembershipInfo> {
        val day = asOf ?: today()
        return infos(
            store
                .listForPerson(personId)
                .filter { it.isCurrentOn(day) }
                .sortedWith(order)
                .take(MembershipLookup.MAX_ITEMS),
        )
    }

    private val order: Comparator<Membership> = compareBy({ it.createdAt }, { it.id })

    private fun infos(found: List<Membership>): List<MembershipInfo> {
        val codes = names.findMany(found.map { it.relationshipNameId }.distinct()).associate { it.id to it.code }
        return found.map {
            MembershipInfo(
                it.id,
                it.companyId,
                it.personId,
                codes[it.relationshipNameId].orEmpty(),
                it.position,
                it.validFrom,
                it.validTo,
                it.reportsToMembershipId,
            )
        }
    }

    // PRD M2: the same person, company and relationship name never overlap. M2a: nor two different records with the same normalised
    // name in the same role, unless a user confirmed they are different humans (PRD P3).
    private fun checkOverlaps(
        companyId: UUID,
        personId: UUID,
        nameId: UUID,
        nameKey: String?,
        from: LocalDate,
        to: LocalDate?,
        except: UUID?,
    ) {
        store.findOverlapping(companyId, personId, nameId, from, to, except)?.let {
            throw ValidationException(listOf(Refusals.duplicate("Parties.Membership.Overlaps", "validFrom", it.id)))
        }
        if (nameKey == null) return
        val namesakes = store.findNamesakeOverlaps(companyId, nameId, nameKey, personId, from, to, except)
        if (namesakes.isEmpty()) return
        val distinct = people.distinctIds(personId).toSet()
        namesakes.firstOrNull { it.personId !in distinct }?.let {
            throw ValidationException(listOf(Refusals.duplicate("Parties.Membership.NamesakeHoldsTheRole", "personId", it.id)))
        }
    }

    // PRD M3 and M4: the manager is a membership of the same company, not this one, and not below this one.
    private fun checkManager(
        membership: Membership,
        managerId: UUID,
    ) {
        if (managerId == membership.id) Refusals.refuse("Parties.Membership.ReportsToItself", "reportsToMembershipId")
        val all = store.listForCompany(membership.companyId).associateBy { it.id }
        if (managerId !in all) Refusals.refuse("Parties.Membership.ManagerNotInCompany", "reportsToMembershipId")
        val seen = mutableSetOf<UUID>()
        var up: UUID? = managerId
        while (up != null && seen.add(up)) {
            if (up == membership.id) Refusals.refuse("Parties.Membership.ReportsToItsSubordinate", "reportsToMembershipId")
            up = all[up]?.reportsToMembershipId
        }
        requireLasts(all.getValue(managerId), membership.validTo, "reportsToMembershipId")
    }

    // PRD M6 from the other side: nobody is put, or kept longer, under a membership that ends before theirs, so that no
    // one in force reports to one that is not.
    private fun requireManagerLasts(
        managerId: UUID?,
        until: LocalDate?,
        field: String,
    ) {
        requireLasts(managerId?.let { store.find(it) } ?: return, until, field)
    }

    private fun requireLasts(
        manager: Membership,
        until: LocalDate?,
        field: String,
    ) {
        val ends = manager.validTo ?: return
        if (until == null || until > ends) Refusals.refuse("Parties.Membership.ManagerEnded", field)
    }

    private fun changed(
        outbox: Outbox,
        membership: Membership,
        before: tools.jackson.databind.node.ObjectNode,
        type: String,
    ) {
        membership.updatedAt = clock.instant()
        membership.version = newVersion()
        store.save(membership)
        publish(outbox, type, membership)
        audit.change(outbox, "Membership", AuditKind.UPDATE, membership.id, before, PartiesAudit.snapshot(membership))
    }

    private fun publish(
        outbox: Outbox,
        type: String,
        membership: Membership,
    ) {
        outbox.publish(type, MembershipEventData(membership.id, membership.companyId, membership.personId), membership.id.toString())
    }

    public companion object {
        public const val CREATED: String = "parties.membership.created"
        public const val UPDATED: String = "parties.membership.updated"
        public const val ENDED: String = "parties.membership.ended"
    }
}
