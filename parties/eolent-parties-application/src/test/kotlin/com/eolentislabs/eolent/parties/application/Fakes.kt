package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.events.EventContext
import com.eolentislabs.eolent.kernel.events.EventEnvelope
import com.eolentislabs.eolent.kernel.events.TraceContext
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.DeferredEvent
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.PersonDistinctPair
import com.eolentislabs.eolent.parties.domain.RelationshipName
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** An outbox that remembers the types and subjects of the events published. */
class RecordingOutbox : Outbox {
    val published = mutableListOf<Pair<String, Any>>()
    override val pending: List<EventEnvelope> get() = emptyList()
    override val deferred: List<DeferredEvent> get() = emptyList()

    override fun add(envelope: EventEnvelope) = error("not used")

    override fun publish(
        type: String,
        data: Any,
        subject: String?,
    ): EventEnvelope {
        published += type to data
        return EventEnvelope(
            UUID.randomUUID(),
            "urn:eolent:module:parties",
            type,
            Instant.EPOCH,
            tools.jackson.databind.node.JsonNodeFactory.instance
                .objectNode(),
            EventContext.SYSTEM,
            TraceContext.newTrace(),
            subject,
        )
    }

    override fun publishAfterNumbering(
        type: String,
        subject: String?,
        data: () -> Any,
    ): UUID = error("not used")

    override fun clear() = Unit
}

/** Runs the work at once; the stores of the tests are in memory, so there is nothing to commit. */
class InlineUnitOfWork(
    val outbox: RecordingOutbox = RecordingOutbox(),
) : UnitOfWork {
    override fun <T> run(work: (Outbox) -> T): T = work(outbox)

    override fun <T> runSerializable(work: (Outbox) -> T): T = work(outbox)

    override fun <T> runRetryingConflicts(work: (Outbox) -> T): T = work(outbox)
}

class SequentialIds : IdGenerator {
    private var next = 1L

    override fun next(): UUID = UUID(0, next++)
}

class TickingClock(
    var now: Instant = Instant.parse("2026-03-01T10:00:00Z"),
) : Clock() {
    override fun getZone() = ZoneOffset.UTC

    override fun withZone(zone: java.time.ZoneId?): Clock = this

    override fun instant(): Instant = now.also { now = now.plusSeconds(1) }
}

private fun <T> position(
    items: List<T>,
    after: ListPosition?,
    limit: Int,
    created: (T) -> Instant,
    id: (T) -> UUID,
): Page<T> {
    val sorted = items.sortedWith(compareByDescending<T> { created(it) }.thenByDescending { id(it) })
    val rest =
        if (after ==
            null
        ) {
            sorted
        } else {
            sorted.filter { created(it) < after.createdAt || (created(it) == after.createdAt && id(it) < after.id) }
        }
    return Page(rest.take(limit), rest.size > limit)
}

class MemoryCompanies : CompanyStore {
    val rows = linkedMapOf<UUID, Company>()

    override fun flush() = Unit

    override fun find(id: UUID) = rows[id]

    override fun findMany(ids: Collection<UUID>) = ids.mapNotNull(rows::get)

    private fun duplicate(company: Company) =
        company.taxKey != null && rows.values.any { it.id != company.id && it.taxKey == company.taxKey }

    private fun listed(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ) = rows.values.filter { (includeDeactivated || it.isActive) && (!duplicateTaxNumber || duplicate(it)) }

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ): List<Company> {
        val number = PartyText.number(text)
        val keys = number?.let(PartyText::taxSearchKeys).orEmpty()
        val lower = text.lowercase()
        return listed(includeDeactivated, duplicateTaxNumber)
            .filter { !it.isErased }
            .filter { c ->
                c.name.lowercase().contains(lower) ||
                    (
                        number != null &&
                            (
                                c.registrationNumber == number || c.taxNumber == number || c.taxKey in keys ||
                                    c.numbers.any { it.value == number || (it.type == "vat" && it.valueKey in keys) }
                            )
                    )
            }.sortedBy { it.name }
            .take(limit)
    }

    override fun findByTaxKey(
        taxKey: String,
        except: UUID?,
    ) = rows.values
        .filter { it.taxKey == taxKey && it.id != except }
        .minWithOrNull(compareBy({ it.taxClaim == null }, { it.createdAt }, { it.id }))
        ?.id

    override fun isTaxClaimed(
        taxKey: String,
        except: UUID,
    ) = rows.values.any { it.taxClaim == taxKey && it.id != except }

    override fun findByVatKey(
        valueKey: String,
        except: UUID,
    ) = rows.values.firstOrNull { c -> c.id != except && c.numbers.any { it.type == "vat" && it.valueKey == valueKey } }?.id

    override fun findByNumber(
        uniqueScope: String,
        valueKey: String,
        exceptNumberId: UUID,
    ) = rows.values
        .firstOrNull { c ->
            c.numbers.any { it.uniqueScope == uniqueScope && it.valueKey == valueKey && it.id != exceptNumberId }
        }?.id

    override fun findByRegistrationNumber(
        country: String,
        number: String,
        except: UUID?,
    ) = rows.values.firstOrNull { it.country == country && it.registrationNumber == number && it.id != except }?.id

    override fun findByTaxNumber(
        country: String,
        number: String,
        except: UUID?,
    ) = rows.values.firstOrNull { it.country == country && it.taxNumber == number && it.id != except }?.id

    override fun findByPerson(
        personId: UUID,
        except: UUID?,
    ) = rows.values.firstOrNull { it.personId == personId && it.id != except }?.id

    override fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
        search: String?,
    ) = position(matching(includeDeactivated, duplicateTaxNumber, search), after, limit, { it.createdAt }, { it.id })

    override fun count(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
        search: String?,
    ) = matching(includeDeactivated, duplicateTaxNumber, search).size.toLong()

    private fun matching(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
        text: String?,
    ) = text?.let { search(it, Int.MAX_VALUE, includeDeactivated, duplicateTaxNumber) } ?: listed(includeDeactivated, duplicateTaxNumber)

    override fun add(company: Company) {
        rows[company.id] = company
    }

    override fun save(company: Company) = Unit
}

class MemoryPeople(
    private val companies: MemoryCompanies,
) : PersonStore {
    val rows = linkedMapOf<UUID, Person>()
    val pairs = mutableListOf<PersonDistinctPair>()

    override fun flush() = Unit

    override fun find(id: UUID) = rows[id]

    override fun findMany(ids: Collection<UUID>) = ids.mapNotNull(rows::get)

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<Person> {
        val words = PartyText.plain(text).split(' ').filter { it.isNotEmpty() }
        return rows.values
            .filter { !it.isErased && (includeDeactivated || it.isActive) }
            .filter { p -> words.all { p.nameKey.contains(it) } }
            .sortedWith(compareBy({ it.lastName }, { it.firstName }))
            .take(limit)
    }

    override fun findByEmails(emails: Collection<String>): List<Pair<String, UUID>> =
        rows.values.mapNotNull { person -> person.email?.takeIf { it in emails }?.let { it to person.id } }

    override fun findByEmail(
        email: String,
        except: UUID?,
    ) = rows.values.firstOrNull { it.email == email && it.id != except }?.id

    override fun findNamesakes(
        nameKey: String,
        except: UUID?,
    ) = rows.values.filter { it.nameKey == nameKey && !it.isErased && it.id != except }

    override fun distinctIds(personId: UUID) = pairs.filter { it.personAId == personId }.map { it.personBId }

    override fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        search: String?,
    ) = position(matching(includeDeactivated, search), after, limit, { it.createdAt }, { it.id })

    override fun count(
        includeDeactivated: Boolean,
        search: String?,
    ) = matching(includeDeactivated, search).size.toLong()

    private fun matching(
        includeDeactivated: Boolean,
        text: String?,
    ) = text?.let { search(it, Int.MAX_VALUE, includeDeactivated) } ?: rows.values.filter { includeDeactivated || it.isActive }

    override fun findLinkedCompany(personId: UUID) =
        companies.rows.values
            .firstOrNull { it.personId == personId }
            ?.id

    override fun findLinkedCompanies(personIds: Collection<UUID>): Map<UUID, UUID> =
        personIds.mapNotNull { id -> findLinkedCompany(id)?.let { id to it } }.toMap()

    override fun add(person: Person) {
        rows[person.id] = person
    }

    override fun save(person: Person) = Unit

    override fun addPair(pair: PersonDistinctPair) {
        pairs += pair
    }
}

class MemoryNames : RelationshipNameStore {
    val rows = linkedMapOf<UUID, RelationshipName>()

    override fun flush() = Unit

    override fun find(id: UUID) = rows[id]

    override fun findMany(ids: Collection<UUID>) = ids.mapNotNull(rows::get)

    override fun list(includeDeactivated: Boolean) = rows.values.filter { includeDeactivated || it.isActive }.sortedBy { it.code }

    override fun findByCode(code: String) = rows.values.firstOrNull { it.code == code }?.id

    override fun count() = rows.size.toLong()

    override fun add(name: RelationshipName) {
        rows[name.id] = name
    }

    override fun save(name: RelationshipName) = Unit
}

class MemoryMemberships(
    private val people: MemoryPeople,
) : MembershipStore {
    val rows = linkedMapOf<UUID, Membership>()

    override fun flush() = Unit

    override fun find(id: UUID) = rows[id]

    override fun findMany(ids: Collection<UUID>) = ids.mapNotNull(rows::get)

    override fun listForCompany(companyId: UUID) = rows.values.filter { it.companyId == companyId }

    override fun listForPerson(personId: UUID) = rows.values.filter { it.personId == personId }

    override fun findOverlapping(
        companyId: UUID,
        personId: UUID,
        relationshipNameId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ) = rows.values.firstOrNull {
        it.companyId == companyId && it.personId == personId && it.relationshipNameId == relationshipNameId && it.id != except &&
            it.overlaps(firstDay, lastDay)
    }

    override fun findNamesakeOverlaps(
        companyId: UUID,
        relationshipNameId: UUID,
        nameKey: String,
        personId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ) = rows.values.filter {
        val person = people.rows.getValue(it.personId)
        it.companyId == companyId && it.relationshipNameId == relationshipNameId && it.id != except && person.nameKey == nameKey &&
            !person.isErased && person.id != personId && it.overlaps(firstDay, lastDay)
    }

    override fun subordinatesOf(managerId: UUID) = rows.values.filter { it.reportsToMembershipId == managerId }

    private fun filtered(filter: MembershipFilter) =
        rows.values.filter {
            (filter.companyId == null || it.companyId == filter.companyId) && (filter.personId == null || it.personId == filter.personId) &&
                (filter.relationshipNameId == null || it.relationshipNameId == filter.relationshipNameId) &&
                (filter.asOf == null || it.isCurrentOn(filter.asOf))
        }

    override fun list(
        limit: Int,
        after: ListPosition?,
        filter: MembershipFilter,
    ) = position(filtered(filter), after, limit, { it.createdAt }, { it.id })

    override fun count(filter: MembershipFilter) = filtered(filter).size.toLong()

    override fun add(membership: Membership) {
        rows[membership.id] = membership
    }

    override fun save(membership: Membership) = Unit
}

class MemoryErasure(
    private val people: MemoryPeople,
) : ErasureStore {
    val tombstones = mutableSetOf<Pair<String, String>>()

    override fun flush() = Unit

    override fun addTombstone(
        entityType: String,
        keyHash: String,
        erasedAt: Instant,
    ) {
        tombstones += entityType to keyHash
    }

    override fun hasTombstone(
        entityType: String,
        keyHash: String,
    ) = (entityType to keyHash) in tombstones

    override fun removePairsOf(personId: UUID): Int {
        val before = people.pairs.size
        people.pairs.removeAll { it.personAId == personId || it.personBId == personId }
        return before - people.pairs.size
    }
}

/** Everything the services need, wired in memory. */
class World(
    val confirmer: UUID? = UUID(9, 9),
) {
    val unit = InlineUnitOfWork()
    val ids = SequentialIds()
    val clock = TickingClock()
    val companyStore = MemoryCompanies()
    val peopleStore = MemoryPeople(companyStore)
    val nameStore = MemoryNames()
    val membershipStore = MemoryMemberships(peopleStore)
    val erasureStore = MemoryErasure(peopleStore)
    val hasher = LegacyKeyHasher { type, id -> "h:$type:$id" }

    /** Set to make the caller one who may not read people (C7). */
    var mayReadPeople = true
    val linkGuard = PersonLinkGuard { if (!mayReadPeople) throw PlatformException(PlatformErrors.FORBIDDEN) }
    val companies = CompanyService(companyStore, peopleStore, unit, ids, clock, linkGuard)
    val people = PersonService(peopleStore, unit, ids, clock, { confirmer })
    val names = RelationshipNameService(nameStore, unit, ids, clock)
    val memberships = MembershipService(membershipStore, companyStore, peopleStore, nameStore, names, unit, ids, clock)
    val erasure = ErasureService(companyStore, peopleStore, erasureStore, hasher, unit, clock, membershipStore)
    val writer = PartyWriterService(people, companies, memberships, names, nameStore)
    val events: List<String> get() = unit.outbox.published.map { it.first }
    val none: (Any) -> Unit = {}
}
