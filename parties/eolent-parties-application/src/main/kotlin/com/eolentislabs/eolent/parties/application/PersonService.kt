package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.ErrorCode
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import com.eolentislabs.eolent.kernel.errors.WarningRecord
import com.eolentislabs.eolent.kernel.errors.Warnings
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.contracts.PersonInfo
import com.eolentislabs.eolent.parties.contracts.PersonLookup
import com.eolentislabs.eolent.parties.domain.PartyStatuses
import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.PersonDistinctPair
import java.time.Clock
import java.util.UUID

/** The data of the person events (`parties.person.*`). */
public data class PersonEventData(
    val personId: UUID,
)

/** The use cases of people (PRD P1 to P3, D1), and the person lookup other modules use. */
public class PersonService(
    private val store: PersonStore,
    private val unit: UnitOfWork,
    private val ids: IdGenerator,
    private val clock: Clock,
    private val confirmer: DistinctConfirmer,
    audit: AuditTrail? = null,
    private val warnings: Warnings? = null,
) : PersonLookup {
    private val audit = PartiesAudit(audit)

    /** Creates a person; refuses a duplicate e-mail, and a namesake unless the caller may confirm and did. */
    public fun create(request: CreatePerson): Person = PartiesTransactions.run(unit) { outbox -> createIn(outbox, request, ids.next()) }

    // The create with an id the caller chose (PRD K6): a record of the current tenant with this id is returned as it is.
    internal fun createWithId(
        id: UUID,
        request: CreatePerson,
    ): Person = PartiesTransactions.run(unit) { outbox -> store.find(id) ?: createIn(outbox, request, id) }

    private fun createIn(
        outbox: Outbox,
        request: CreatePerson,
        id: UUID,
    ): Person {
        val draft = PersonDraft.from(request)
        draft.validate()
        val person = Person(id, clock.instant())
        draft.applyTo(person)
        refuseEmail(person)
        // Added before the namesake check: a confirmed pair points at this person, so the row must exist when the pair is written.
        person.version = newVersion()
        store.add(person)
        checkNamesakes(outbox, person, WarningRecord.creating(person.id), request.confirmDistinct)
        outbox.publish(CREATED, PersonEventData(person.id), person.id.toString())
        audit.change(outbox, "Person", AuditKind.CREATE, person.id, null, PartiesAudit.snapshot(person))
        return person
    }

    public fun getRequired(id: UUID): Person = store.find(id) ?: notFound()

    public fun update(
        id: UUID,
        body: Any?,
        precondition: (Person) -> Unit,
    ): Person =
        PartiesTransactions.run(unit) { outbox ->
            val person = getRequired(id).also(precondition)
            // An erased person is a placeholder: nothing is written back onto it.
            if (person.isErased) Refusals.refuse("Parties.Person.Erased", "status")
            val patch = MergePatch.read(body, PersonDraft.PATCH_NAMES, PersonDraft.PATCH_BOOLEANS)
            patch.throwIfInvalid()
            val draft = PersonDraft.from(person, patch)
            draft.validate()
            // The checks run on a copy, so a refused change leaves the loaded person as it was.
            val candidate = Person(person.id, person.createdAt)
            draft.applyTo(candidate)
            if (candidate.email != person.email) refuseEmail(candidate)
            if (candidate.nameKey != person.nameKey) {
                checkNamesakes(outbox, candidate, WarningRecord.existing(candidate.id), patch.get("confirmDistinct") == "true")
            }
            val before = PartiesAudit.snapshot(person)
            draft.applyTo(person)
            changed(outbox, person, before, UPDATED)
            person
        }

    public fun deactivate(
        id: UUID,
        precondition: (Person) -> Unit,
    ): Person =
        PartiesTransactions.run(unit) { outbox ->
            val person = getRequired(id).also(precondition)
            if (person.isActive) {
                val before = PartiesAudit.snapshot(person)
                person.status = PartyStatuses.DEACTIVATED
                changed(outbox, person, before, DEACTIVATED)
            }
            person
        }

    public fun reactivate(
        id: UUID,
        precondition: (Person) -> Unit,
    ): Person =
        PartiesTransactions.run(unit) { outbox ->
            val person = getRequired(id).also(precondition)
            if (person.isErased) Refusals.refuse("Parties.Person.Erased", "status")
            if (!person.isActive) {
                val before = PartiesAudit.snapshot(person)
                person.status = PartyStatuses.ACTIVE
                changed(outbox, person, before, REACTIVATED)
            }
            person
        }

    public fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        search: String? = null,
    ): Page<Person> = store.list(limit, after, includeDeactivated, search)

    public fun count(
        includeDeactivated: Boolean,
        search: String? = null,
    ): Long = store.count(includeDeactivated, search)

    public fun searchPeople(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<Person> = if (text.isBlank()) emptyList() else store.search(text, limit, includeDeactivated)

    /** The company of kind naturalPerson that is the same human, if any. */
    public fun findLinkedCompany(personId: UUID): UUID? = store.findLinkedCompany(personId)

    /** The linked company of each of these people that has one, by person id. */
    public fun findLinkedCompanies(personIds: Collection<UUID>): Map<UUID, UUID> =
        if (personIds.isEmpty()) emptyMap() else store.findLinkedCompanies(personIds)

    override fun get(id: UUID): PersonInfo? = store.find(id)?.let(::info)

    override fun getMany(ids: Collection<UUID>): List<PersonInfo> {
        require(ids.size <= PersonLookup.MAX_ITEMS) { "At most ${PersonLookup.MAX_ITEMS} ids." }
        return store.findMany(ids).map(::info)
    }

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<PersonInfo> {
        require(limit in 1..PersonLookup.MAX_ITEMS) { "The limit is 1 to ${PersonLookup.MAX_ITEMS}." }
        return searchPeople(text, limit, includeDeactivated).map(::info)
    }

    private fun refuseEmail(person: Person) {
        val email = person.email ?: return
        store.findByEmail(email, person.id)?.let {
            throw ValidationException(listOf(Refusals.duplicate("Parties.Person.EmailExists", "email", it)))
        }
    }

    // A namesake is refused unless the caller may confirm and did; a confirmed pair is stored in both directions with the user and
    // the time and written to the audit log (PRD P3).
    private fun checkNamesakes(
        outbox: Outbox,
        person: Person,
        record: WarningRecord,
        confirm: Boolean,
    ) {
        val namesakes = store.findNamesakes(person.nameKey, person.id)
        if (namesakes.isEmpty()) return
        val known = store.distinctIds(person.id).toSet()
        val unconfirmed = namesakes.filter { it.id !in known }
        if (unconfirmed.isEmpty()) return
        // Two ways to say that this is a different human (PRD P3): confirmDistinct in the body, or the key of the warning
        // in Eolent-Confirm (hub spec/warnings.md). The key names the name and the namesakes that were seen, so another
        // namesake, or another name, is asked again; it is given only to who holds the permission.
        if (!confirm) refuseNamesakes(record, person, unconfirmed)
        val user = confirmer.confirmer() ?: throw PlatformException(PlatformErrors.FORBIDDEN)
        val now = clock.instant()
        for (other in unconfirmed) {
            for (pair in listOf(PersonDistinctPair(person.id, other.id, user, now), PersonDistinctPair(other.id, person.id, user, now))) {
                store.addPair(pair)
                audit.confirmed(outbox, pair)
            }
        }
    }

    private fun refuseNamesakes(
        record: WarningRecord,
        person: Person,
        namesakes: List<Person>,
    ) {
        val first = namesakes.first().id
        if (warnings == null) {
            throw ValidationException(listOf(Refusals.duplicate(NAME_EXISTS, "lastName", first)))
        }
        val problems = mutableListOf<ValidationItem>()
        warnings.add(
            problems,
            record,
            ErrorCode(NAME_EXISTS),
            listOf(person.nameKey, namesakes.map { it.id.toString() }.sorted()),
            ProblemLocation.Pointer("/lastName"),
        )
        if (problems.isNotEmpty()) throw ValidationException(problems)
    }

    private fun changed(
        outbox: Outbox,
        person: Person,
        before: tools.jackson.databind.node.ObjectNode,
        type: String,
    ) {
        person.updatedAt = clock.instant()
        person.version = newVersion()
        store.save(person)
        outbox.publish(type, PersonEventData(person.id), person.id.toString())
        audit.change(outbox, "Person", AuditKind.UPDATE, person.id, before, PartiesAudit.snapshot(person))
    }

    public companion object {
        private const val NAME_EXISTS = "Parties.Person.NameExists"

        public const val CREATED: String = "parties.person.created"
        public const val UPDATED: String = "parties.person.updated"
        public const val DEACTIVATED: String = "parties.person.deactivated"
        public const val REACTIVATED: String = "parties.person.reactivated"

        public fun info(person: Person): PersonInfo =
            PersonInfo(
                person.id,
                person.firstName,
                person.lastName,
                person.title,
                person.email,
                person.language,
                person.status,
                person.isErased,
            )

        /** The name key the namesake checks use for a first and a last name. */
        public fun nameKey(
            firstName: String?,
            lastName: String?,
        ): String = PartyText.nameKey(firstName, lastName)
    }
}
