package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.ValidationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompanyServiceTest {
    private val w = World()

    private fun acme(
        registration: String? = "123 456",
        country: String? = "cz",
    ) = w.companies.create(CreateCompany("  Acme  ", "legalEntity", registration, "cz-999", country, "INFO@Acme.Example"))

    private fun codes(block: () -> Unit): List<String> = assertFailsWith<ValidationException> { block() }.items.map { it.code.value }

    @Test
    fun `a company is created with normalised values and its event`() {
        val company = acme()
        assertEquals("Acme", company.name)
        assertEquals("123456", company.registrationNumber)
        assertEquals("CZ999", company.taxNumber)
        assertEquals("CZ", company.country)
        assertEquals("info@acme.example", company.email)
        assertTrue(company.version.isNotEmpty())
        assertEquals(listOf("parties.company.created"), w.events)
    }

    @Test
    fun `name and kind are required and a number needs a country`() {
        assertEquals(
            listOf("Eolent.Validation.Required", "Eolent.Validation.Required"),
            codes { w.companies.create(CreateCompany(null, null)) },
        )
        assertEquals(listOf("Eolent.Validation.Invalid"), codes { w.companies.create(CreateCompany("A", "club")) })
        assertEquals(
            listOf("Eolent.Validation.Required"),
            codes {
                w.companies.create(CreateCompany("A", "legalEntity", registrationNumber = "1"))
            },
        )
    }

    @Test
    fun `a registration number is unique per country and a tax number too`() {
        acme()
        assertEquals(
            listOf("Parties.Company.RegistrationNumberExists", "Parties.Company.TaxNumberExists"),
            codes { acme() },
        )
        // another country is another registration number (a tax number is one per tenant, C6)
        w.companies.create(CreateCompany("Acme", "legalEntity", "123456", "SK999", "SK"))
    }

    @Test
    @Trait("requirement", "C1")
    fun `trade name, tax regime and state registration are free text that is changed, cleared and erased`() {
        val company =
            w.companies.create(
                CreateCompany("Acme", "legalEntity", tradeName = " Acme Tools ", taxRegime = "simplified", stateRegistration = " 12.345 "),
            )
        assertEquals("Acme Tools", company.tradeName)
        assertEquals("12.345", company.stateRegistration)
        val changed = w.companies.update(company.id, mapOf("tradeName" to "Tools", "taxRegime" to null), w.none)
        assertEquals("Tools", changed.tradeName)
        assertNull(changed.taxRegime)
        assertEquals("12.345", changed.stateRegistration)
        assertEquals(
            listOf("Eolent.Validation.TooLong", "Eolent.Validation.TooLong"),
            codes { w.companies.create(CreateCompany("X", "legalEntity", taxRegime = "x".repeat(51), stateRegistration = "x".repeat(51))) },
        )
        w.erasure.eraseCompany(company.id, w.none)
        val erased = w.companies.getRequired(company.id)
        assertEquals(listOf(null, null, null), listOf(erased.tradeName, erased.taxRegime, erased.stateRegistration))
    }

    @Test
    fun `a patch changes only what it names and a null clears`() {
        val company = acme()
        val changed = w.companies.update(company.id, mapOf("name" to "Acme 2", "phone" to "+420 1", "email" to null), w.none)
        assertEquals("Acme 2", changed.name)
        assertNull(changed.email)
        assertEquals("123456", changed.registrationNumber)
        assertEquals(listOf("Eolent.Validation.Invalid"), codes { w.companies.update(company.id, mapOf("name" to 5), w.none) })
        assertFailsWith<ValidationException> { w.companies.update(company.id, "x", w.none) }
    }

    @Test
    fun `the precondition runs before the body is looked at`() {
        val company = acme()
        assertFailsWith<IllegalStateException> { w.companies.update(company.id, mapOf("name" to 5)) { error("stale") } }
        assertFailsWith<NotFoundException> { w.companies.getRequired(java.util.UUID(1, 1)) }
    }

    @Test
    fun `the first address is primary and a later primary takes over`() {
        val company = acme()
        val first = w.companies.addAddress(company.id, CreateAddress("postal", "Main 1", city = "Praha", country = "cz"), w.none)
        val a1 = first.addresses.single()
        assertTrue(a1.isPrimary)
        val second =
            w.companies.addAddress(
                company.id,
                CreateAddress("delivery", "Side 2", city = "Brno", country = "CZ", isPrimary = true),
                w.none,
            )
        assertEquals(listOf(false, true), second.addresses.map { it.isPrimary })
        assertEquals(1, second.addresses.count { it.isPrimary })
    }

    @Test
    fun `the primary address cannot be turned off, and removing it promotes the oldest`() {
        val company = acme()
        w.companies.addAddress(company.id, CreateAddress("postal", "A", city = "X", country = "CZ"), w.none)
        w.companies.addAddress(company.id, CreateAddress("postal", "B", city = "X", country = "CZ"), w.none)
        w.companies.addAddress(company.id, CreateAddress("postal", "C", city = "X", country = "CZ"), w.none)
        val primary = company.addresses.first { it.isPrimary }
        assertEquals(
            listOf("Parties.Address.PrimaryCannotBeCleared"),
            codes {
                w.companies.updateAddress(
                    company.id,
                    primary.id,
                    mapOf("isPrimary" to false),
                    w.none,
                )
            },
        )
        w.companies.removeAddress(company.id, primary.id, w.none)
        assertEquals("B", company.primaryAddress!!.line1)
        assertFailsWith<NotFoundException> { w.companies.removeAddress(company.id, primary.id, w.none) }
    }

    @Test
    fun `deactivate and reactivate are repeatable, an erased company stays erased`() {
        val company = acme()
        w.companies.deactivate(company.id, w.none)
        w.companies.deactivate(company.id, w.none)
        assertEquals(listOf("parties.company.created", "parties.company.deactivated"), w.events)
        assertEquals(
            1,
            w.companies
                .list(10, null, true)
                .items.size,
        )
        assertEquals(
            0,
            w.companies
                .list(10, null, false)
                .items.size,
        )
        w.companies.reactivate(company.id, w.none)
        w.erasure.eraseCompany(company.id, w.none)
        assertEquals(listOf("Parties.Company.Erased"), codes { w.companies.reactivate(company.id, w.none) })
    }

    @Test
    @Trait("requirement", "D3")
    fun `deactivating an erased company changes nothing and succeeds`() {
        val company = acme()
        w.erasure.eraseCompany(company.id, w.none)
        val version = company.version
        val events = w.events.size
        assertEquals(version, w.companies.deactivate(company.id, w.none).version)
        assertEquals(events, w.events.size)
    }

    @Test
    @Trait("requirement", "C9")
    fun `an edited address keeps its id, and can become the primary one`() {
        val company = acme()
        w.companies.addAddress(company.id, CreateAddress("postal", "A", city = "X", country = "CZ"), w.none)
        w.companies.addAddress(company.id, CreateAddress("postal", "B", city = "X", country = "CZ"), w.none)
        val second = company.addresses.single { it.line1 == "B" }
        val version = company.version
        w.companies.updateAddress(company.id, second.id, mapOf("city" to "Brno", "isPrimary" to true), w.none)
        assertEquals(listOf(second.id), company.addresses.filter { it.isPrimary }.map { it.id })
        assertEquals("Brno", company.addresses.single { it.id == second.id }.city)
        assertEquals(2, company.addresses.size)
        assertTrue(company.version != version)
    }

    @Test
    fun `an erased company and its addresses take no change`() {
        val company = acme()
        w.erasure.eraseCompany(company.id, w.none)
        val events = w.events.size
        val erased = listOf("Parties.Company.Erased")
        assertEquals(erased, codes { w.companies.update(company.id, mapOf("name" to "Other"), w.none) })
        assertEquals(
            erased,
            codes { w.companies.addAddress(company.id, CreateAddress("postal", "Main 1", city = "Praha", country = "CZ"), w.none) },
        )
        assertEquals(erased, codes { w.companies.updateAddress(company.id, java.util.UUID(0, 1), mapOf("city" to "Brno"), w.none) })
        assertEquals(erased, codes { w.companies.removeAddress(company.id, java.util.UUID(0, 1), w.none) })
        assertEquals(events, w.events.size)
        assertTrue(w.companies.getRequired(company.id).name != "Other")
    }

    @Test
    fun `a company of kind naturalPerson links to one active person, once`() {
        val person = w.people.create(CreatePerson("Jan", "Novak"))
        val a = w.companies.create(CreateCompany("Jan Novak", "naturalPerson"))
        val b = w.companies.create(CreateCompany("Jan Novak 2", "naturalPerson"))
        assertEquals(
            listOf("Eolent.Validation.Invalid"),
            codes {
                w.companies.update(acme().id, mapOf("personId" to person.id.toString()), w.none)
            },
        )
        w.companies.update(a.id, mapOf("personId" to person.id.toString()), w.none)
        assertEquals(
            listOf("Parties.Company.PersonAlreadyLinked"),
            codes {
                w.companies.update(
                    b.id,
                    mapOf("personId" to person.id.toString()),
                    w.none,
                )
            },
        )
        assertEquals(
            listOf("Parties.Company.PersonNotFound"),
            codes {
                w.companies.update(
                    b.id,
                    mapOf("personId" to java.util.UUID(7, 7).toString()),
                    w.none,
                )
            },
        )
    }

    @Test
    fun `the lookup shows the primary address first and no personal facts`() {
        val company = acme()
        w.companies.addAddress(company.id, CreateAddress("postal", "A", city = "X", country = "CZ"), w.none)
        w.companies.addAddress(company.id, CreateAddress("postal", "B", city = "X", country = "CZ", isPrimary = true), w.none)
        val info = w.companies.get(company.id)!!
        assertEquals("B", info.primaryAddress!!.line1)
        assertEquals(listOf("A"), info.otherAddresses.map { it.line1 })
        assertEquals(listOf(info), w.companies.search("123456", 5, false))
        assertTrue(w.companies.search("   ", 5, false).isEmpty())
    }
}
