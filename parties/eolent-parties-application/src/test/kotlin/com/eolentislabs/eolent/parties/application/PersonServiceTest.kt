package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.errors.ValidationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PersonServiceTest {
    private val w = World()

    private fun codes(block: () -> Unit): List<String> = assertFailsWith<ValidationException> { block() }.items.map { it.code.value }

    @Test
    fun `a person is created and an e-mail is unique`() {
        val person = w.people.create(CreatePerson(" Jan ", "Nowak", email = "Jan@Example.com"))
        assertEquals("jan@example.com", person.email)
        assertEquals("jan nowak", person.nameKey)
        assertEquals(
            listOf("Parties.Person.EmailExists"),
            codes { w.people.create(CreatePerson("Eva", "Svobodova", email = "jan@example.com")) },
        )
    }

    @Test
    fun `an erased person is not reactivated and takes no change`() {
        val person = w.people.create(CreatePerson("Jan", "Nowak"))
        w.erasure.erasePerson(person.id, w.none)
        assertEquals(listOf("Parties.Person.Erased"), codes { w.people.reactivate(person.id, w.none) })
        val events = w.events.size
        assertEquals(listOf("Parties.Person.Erased"), codes { w.people.update(person.id, mapOf("firstName" to "Honza"), w.none) })
        assertEquals(events, w.events.size)
        assertTrue(w.people.getRequired(person.id).firstName != "Honza")
        assertTrue(w.people.getRequired(person.id).isErased)
    }

    @Test
    fun `two names of the longest size make a key that fits and a longer name is refused`() {
        val person = w.people.create(CreatePerson("a".repeat(100), "b".repeat(100)))
        assertEquals(201, person.nameKey.length)
        assertEquals(listOf("Eolent.Validation.TooLong"), codes { w.people.create(CreatePerson("a".repeat(101), "Nowak")) })
    }

    @Test
    fun `names are compared without accents, case and order`() {
        w.people.create(CreatePerson("Jan", "Nowak"))
        assertEquals(listOf("Parties.Person.NameExists"), codes { w.people.create(CreatePerson("NOWAK", "Ján")) })
    }

    @Test
    fun `a namesake is created only when confirmed, by a caller who may`() {
        val first = w.people.create(CreatePerson("Jan", "Nowak"))
        val second = w.people.create(CreatePerson("Jan", "Nowak", confirmDistinct = true))
        assertEquals(listOf(second.id), w.peopleStore.distinctIds(first.id))
        assertEquals(listOf(first.id), w.peopleStore.distinctIds(second.id))
        // a known pair is not asked again
        w.people.create(CreatePerson("Jan", "Nowak", confirmDistinct = true))
        val without = World(confirmer = null)
        without.people.create(CreatePerson("Eva", "Kral"))
        assertFailsWith<PlatformException> { without.people.create(CreatePerson("Eva", "Kral", confirmDistinct = true)) }
    }

    @Test
    fun `an update checks the e-mail and the name only when they change`() {
        val a = w.people.create(CreatePerson("Jan", "Nowak", email = "a@example.com"))
        val b = w.people.create(CreatePerson("Eva", "Kral", email = "b@example.com"))
        assertEquals(listOf("Parties.Person.EmailExists"), codes { w.people.update(b.id, mapOf("email" to "A@example.com"), w.none) })
        assertEquals(
            listOf("Parties.Person.NameExists"),
            codes {
                w.people.update(b.id, mapOf("firstName" to "Jan", "lastName" to "Nowak"), w.none)
            },
        )
        w.people.update(b.id, mapOf("firstName" to "Jan", "lastName" to "Nowak", "confirmDistinct" to true), w.none)
        assertEquals(listOf(a.id), w.peopleStore.distinctIds(b.id))
        assertEquals(listOf("Eolent.Validation.Invalid"), codes { w.people.update(b.id, mapOf("confirmDistinct" to "yes"), w.none) })
    }

    @Test
    fun `search finds by words of the name and the list pages newest first`() {
        val people = (1..5).map { w.people.create(CreatePerson("Eva", "Kral$it")) }
        assertEquals(5, w.people.search("eva kral", 10, false).size)
        assertEquals(1, w.people.search("kral3", 10, false).size)
        val page = w.people.list(2, null, false)
        assertEquals(listOf(people[4].id, people[3].id), page.items.map { it.id })
        assertTrue(page.hasMore)
        val next = w.people.list(2, ListPosition(page.items.last().createdAt, page.items.last().id), false)
        assertEquals(listOf(people[2].id, people[1].id), next.items.map { it.id })
    }

    @Test
    fun `erasing a person replaces the facts, keeps the id and takes the pairs away`() {
        val a = w.people.create(CreatePerson("Jan", "Nowak", email = "a@example.com"))
        val b = w.people.create(CreatePerson("Jan", "Nowak", confirmDistinct = true))
        w.peopleStore.find(a.id)!!.legacyId = "old:7"
        w.erasure.erasePerson(a.id, w.none)
        val erased = w.people.getRequired(a.id)
        assertTrue(erased.isErased)
        assertEquals(null, erased.email)
        assertTrue(w.peopleStore.distinctIds(b.id).isEmpty())
        assertTrue(w.erasureStore.hasTombstone("person", "h:person:old:7"))
        assertTrue("parties.person.erased" in w.events)
        // an erased person is not a namesake any more
        w.people.create(CreatePerson("Erased", "person ${a.id.toString().replace("-", "").takeLast(12)}"))
    }

    @Test
    fun `erasing a company of kind naturalPerson erases the person too, once`() {
        val person = w.people.create(CreatePerson("Jan", "Nowak"))
        val company = w.companies.create(CreateCompany("Jan Nowak", "naturalPerson"))
        w.companies.update(company.id, mapOf("personId" to person.id.toString()), w.none)
        w.erasure.eraseCompany(company.id, w.none)
        assertTrue(w.people.getRequired(person.id).isErased)
        assertEquals(null, w.companies.getRequired(company.id).personId)
        assertEquals(1, w.events.count { it == "parties.company.erased" })
        assertEquals(1, w.events.count { it == "parties.person.erased" })
    }
}

class RaceTest {
    private fun codes(block: () -> Unit) = assertFailsWith<ValidationException> { block() }.items.map { it.code.value }

    @Test
    @Trait("requirement", "X4")
    fun `a raced unique index is repeated, then answered with the message of its rule`() {
        var attempts = 0
        val unit =
            object : com.eolentislabs.eolent.kernel.persistence.UnitOfWork {
                override fun <T> run(work: (com.eolentislabs.eolent.kernel.outbox.Outbox) -> T): T = error("not used")

                override fun <T> runSerializable(work: (com.eolentislabs.eolent.kernel.outbox.Outbox) -> T): T {
                    attempts++
                    throw com.eolentislabs.eolent.kernel.persistence
                        .UniqueViolationException("parties_person.uq_parties_person_email")
                }

                override fun <T> runRetryingConflicts(work: (com.eolentislabs.eolent.kernel.outbox.Outbox) -> T): T = error("not used")
            }
        assertEquals(listOf("Parties.Person.EmailRaced"), codes { PartiesTransactions.run(unit) { } })
        assertEquals(3, attempts)
        val other =
            com.eolentislabs.eolent.kernel.persistence
                .UniqueViolationException("something_else")
        assertEquals(listOf("Parties.Request.Conflict"), codes { PartiesTransactions.map(other) })
        // a name that merely contains a word of a rule's index is not that rule
        assertEquals(
            listOf("Parties.Request.Conflict"),
            codes {
                PartiesTransactions.map(
                    com.eolentislabs.eolent.kernel.persistence
                        .UniqueViolationException("syntax_tax_x"),
                )
            },
        )
    }

    @Test
    fun `an erased person and an erased company take no change`() {
        val w = World()
        val person = w.people.create(CreatePerson("Jan", "Nowak"))
        val company = w.companies.create(CreateCompany("Acme", "legalEntity"))
        w.erasure.erasePerson(person.id, w.none)
        w.erasure.eraseCompany(company.id, w.none)
        assertEquals(listOf("Parties.Person.Erased"), codes { w.people.update(person.id, mapOf("note" to "x"), w.none) })
        assertEquals(listOf("Parties.Company.Erased"), codes { w.companies.update(company.id, mapOf("note" to "x"), w.none) })
        assertEquals(
            listOf("Parties.Company.Erased"),
            codes { w.companies.addAddress(company.id, CreateAddress("postal", "A", city = "X", country = "CZ"), w.none) },
        )
    }
}
