package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.parties.contracts.NewCompany
import com.eolentislabs.eolent.parties.contracts.NewMembership
import com.eolentislabs.eolent.parties.contracts.NewPerson
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.PartyText
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** Tax numbers (C6), the link to a person (C7), further numbers (C8), erasure of a position (D6) and the writer (K5 to K7). */
class PartyRulesTest {
    private val w = World()

    private fun company(
        name: String = "Acme",
        tax: String? = null,
        country: String? = "CZ",
    ) = w.companies.create(CreateCompany(name, "legalEntity", taxNumber = tax, country = country))

    private fun codes(block: () -> Unit): List<Pair<String, String?>> =
        assertFailsWith<ValidationException> { block() }.items.map { it.code.value to it.location.toString().field() }

    private fun String.field() = substringAfter('/', "").substringBefore(')')

    private fun code(block: () -> Unit): String =
        assertFailsWith<ValidationException> { block() }
            .items
            .single()
            .code.value

    private fun number(
        company: Company,
        type: String?,
        value: String?,
        country: String? = "DE",
        label: String? = null,
    ) = w.companies
        .addNumber(company.id, CreateCompanyNumber(type, value, country, label), w.none)
        .numbers
        .last()

    @Test
    @Trait("requirement", "C6")
    fun `the comparison form of a tax number always starts with a country prefix`() {
        fun key(
            country: String?,
            number: String,
        ) = PartyText.taxKey(country, number)
        assertEquals("CZ12345678", key("CZ", "12345678"))
        assertEquals("CZ12345678", key("CZ", "CZ12345678"))
        assertEquals("CZ12345678", key(null, "CZ12345678"))
        assertEquals("EL123", key("GR", "123"))
        assertEquals("EL123", key("GR", "EL123"))
        assertEquals("XI123", key("GB", "XI123"))
        assertEquals("GB123", key("GB", "GB123"))
        assertEquals("GB123", key("GB", "123"))
        // a prefix of another country is the number's own
        assertEquals("DE123", key("CZ", "DE123"))
        // GB is a prefix only for a company of the United Kingdom, and letters without a digit are no prefix
        assertEquals("CZGB123", key("CZ", "GB123"))
        assertEquals("CZATLAS", key("CZ", "ATLAS"))
        assertNull(PartyText.taxKey("CZ", null))
    }

    @Test
    @Trait("requirement", "C6")
    fun `a tax number is taken once per tenant, with or without the prefix and in any country`() {
        val first = company(tax = "12345678")
        assertEquals("12345678", first.taxNumber)
        assertEquals("CZ12345678", first.taxClaim)
        assertEquals("Parties.Company.TaxNumberExists", code { company("B", "CZ 123-456-78") })
        assertEquals("Parties.Company.TaxNumberExists", code { company("C", "CZ12345678", "SK") })
        company("D", "SK12345678", "SK")
    }

    @Test
    @Trait("requirement", "C6")
    fun `the holder may respell its number, and an older duplicate takes no other claimed number`() {
        val first = company(tax = "12345678")
        val twin = company("Twin", "999")
        // As the upgrade leaves a duplicate that existed before the rule: the same comparison form and no claim.
        twin.taxNumber = "CZ12345678"
        twin.country = "SK"
        twin.taxKey = "CZ12345678"
        twin.taxClaim = null
        w.companies.update(first.id, mapOf("taxNumber" to "CZ12345678"), w.none)
        assertEquals("CZ12345678", first.taxClaim)
        w.companies.update(twin.id, mapOf("name" to "Twin 2"), w.none)
        val other = company("Other", "777")
        assertEquals("Parties.Company.TaxNumberExists", code { w.companies.update(other.id, mapOf("taxNumber" to "12345678"), w.none) })
        assertEquals("CZ777", other.taxClaim)
        // the holder gives it up; the duplicate claims it at its next change of the number
        w.companies.update(first.id, mapOf("taxNumber" to null), w.none)
        w.companies.update(twin.id, mapOf("name" to "Twin 3"), w.none)
        assertEquals("CZ12345678", twin.taxClaim)
    }

    @Test
    @Trait("requirement", "C6")
    fun `duplicates from before are listed with the filter, and only they`() {
        val first = company("A", "12345678")
        val twin = company("B", "999")
        twin.taxKey = first.taxKey
        twin.taxClaim = null
        company("C", "555")
        assertEquals(
            setOf(first.id, twin.id),
            w.companies
                .list(10, null, false, true)
                .items
                .map { it.id }
                .toSet(),
        )
        assertEquals(2, w.companies.count(false, true))
        assertEquals(3, w.companies.count(false))
        assertEquals(listOf(twin.id), w.companies.searchCompanies("B", 10, false, true).map { it.id })
    }

    @Test
    @Trait("requirement", "C6")
    fun `a search finds a tax number with and without its prefix`() {
        val bare = company("A", "12345678")
        val prefixed = company("B", "CZ87654321")
        assertEquals(listOf(bare.id), w.companies.searchCompanies("CZ12345678", 10, false).map { it.id })
        assertEquals(listOf(prefixed.id), w.companies.searchCompanies("87654321", 10, false).map { it.id })
    }

    @Test
    @Trait("requirement", "C7")
    fun `a company is created linked to a person under the rules of a change`() {
        val person = w.people.create(CreatePerson("Jan", "Novak"))

        fun linked(
            kind: String = "naturalPerson",
            id: UUID = person.id,
        ) = w.companies.create(CreateCompany("Jan Novak", kind, personId = id))
        assertEquals("Eolent.Validation.Invalid", code { linked("legalEntity") })
        assertEquals("Parties.Company.PersonNotFound", code { linked(id = UUID(7, 7)) })
        assertEquals(person.id, linked().personId)
        assertEquals("Parties.Company.PersonAlreadyLinked", code { linked() })
        val gone = w.people.create(CreatePerson("Eva", "Kral"))
        w.people.deactivate(gone.id, w.none)
        assertEquals("Parties.Company.PersonNotActive", code { linked(id = gone.id) })
    }

    @Test
    @Trait("requirement", "C7")
    fun `linking needs the permission to read people, removing a link does not`() {
        val person = w.people.create(CreatePerson("Jan", "Novak"))
        val company = w.companies.create(CreateCompany("Jan Novak", "naturalPerson", personId = person.id))
        w.mayReadPeople = false
        val before = w.companyStore.rows.size
        assertFailsWith<PlatformException> {
            w.companies.create(CreateCompany("Other", "naturalPerson", personId = person.id))
        }
        assertEquals(before, w.companyStore.rows.size)
        w.companies.update(company.id, mapOf("name" to "J. Novak"), w.none)
        w.companies.update(company.id, mapOf("personId" to null), w.none)
        assertFailsWith<PlatformException> { w.companies.update(company.id, mapOf("personId" to person.id.toString()), w.none) }
    }

    @Test
    @Trait("requirement", "C8")
    fun `a further number is added, changed and removed, and every change is a new version of the company`() {
        val company = company()
        var version = company.version
        val added = number(company, "vat", " de 123-456 ", "de")
        assertEquals(listOf("vat", "DE123456", "DE", "DE123456", "vat:DE"), added.facts())
        assertNotEquals(version, company.version)
        version = company.version
        w.companies.updateNumber(company.id, added.id, mapOf("value" to "DE999"), w.none)
        assertEquals("DE999", company.numbers.single().value)
        assertNotEquals(version, company.version)
        version = company.version
        w.companies.removeNumber(company.id, added.id, w.none)
        assertEquals(0, company.numbers.size)
        assertNotEquals(version, company.version)
        assertEquals(List(3) { "parties.company.updated" }, w.events.takeLast(3))
        assertFailsWith<NotFoundException> { w.companies.removeNumber(company.id, added.id, w.none) }
        assertFailsWith<NotFoundException> { w.companies.updateNumber(company.id, added.id, emptyMap<String, Any>(), w.none) }
    }

    private fun com.eolentislabs.eolent.parties.domain.CompanyNumber.facts() = listOf(type, value, country, valueKey, uniqueScope)

    @Test
    @Trait("requirement", "C8")
    fun `the parts of a further number are checked`() {
        val company = company()
        val required = "Eolent.Validation.Required"
        val invalid = "Eolent.Validation.Invalid"
        assertEquals(listOf(required, required, required), codes { number(company, null, " - ", null) }.map { it.first })
        assertEquals(invalid, code { number(company, "duns", "1") })
        assertEquals("Eolent.Validation.TooLong", code { number(company, "tax", "1".repeat(51)) })
        assertEquals(invalid, code { number(company, "tax", "1", "Germany") })
        assertEquals(invalid, code { number(company, "lei", "1", "DE") })
        assertEquals(invalid, code { number(company, "gln", "1", "DE") })
        assertEquals(invalid, code { number(company, "lei", "1", "") })
        assertEquals(invalid, code { number(company, "tax", "1", label = "x") })
        assertEquals("Eolent.Validation.TooLong", code { number(company, "other", "1", label = "x".repeat(101)) })
        assertEquals(0, company.numbers.size)
        number(company, "lei", "529900T8BM49AURSDO55", null)
    }

    @Test
    @Trait("requirement", "C8")
    fun `a number is unique per type and country in the tenant, and a company has one of a type and country`() {
        val a = company("A")
        val b = company("B")
        val tax = number(a, "tax", "111")
        assertEquals("Parties.Company.NumberTypeExists", code { number(a, "tax", "222") })
        assertEquals("Parties.Company.NumberExists", code { number(b, "tax", "111") })
        number(b, "tax", "111", "AT")
        number(a, "lei", "L1", null)
        assertEquals("Parties.Company.NumberExists", code { number(b, "lei", "L1", null) })
        // "other" is not unique, neither in a company nor in the tenant
        number(a, "other", "1", label = "x")
        number(a, "other", "1", label = "y")
        number(b, "other", "1", label = "x")
        val second = number(b, "eori", "E1")
        assertEquals(
            "Parties.Company.NumberTypeExists",
            code { w.companies.updateNumber(b.id, second.id, mapOf("type" to "tax", "country" to "AT"), w.none) },
        )
        assertEquals("eori", second.type)
        w.companies.updateNumber(a.id, tax.id, mapOf("value" to "111"), w.none)
    }

    @Test
    @Trait("requirement", "C6")
    @Trait("requirement", "C8")
    fun `a vat number is compared with every tax number`() {
        val holder = company("A", "CZ12345678")
        val other = company("B", "555")
        assertEquals("Parties.Company.TaxNumberExists", code { number(other, "vat", "12345678", "CZ") })
        number(other, "vat", "DE9")
        val third = company("C")
        assertEquals("Parties.Company.NumberExists", code { number(third, "vat", "9", "DE") })
        assertEquals("Parties.Company.TaxNumberExists", code { company("D", "DE9", "DE") })
        assertEquals("Parties.Company.TaxNumberExists", code { w.companies.update(third.id, mapOf("taxNumber" to "DE9"), w.none) })
        // the company's own tax number is no conflict
        number(holder, "vat", "CZ12345678", "CZ")
    }

    @Test
    @Trait("requirement", "C8")
    fun `a domestic tax number that is not the VAT number is not compared with the tax numbers`() {
        company("A", "DE123", "DE")
        val other = company("B")
        number(other, "tax", "DE123", "DE")
        number(other, "vat", "DE456", "DE")
        number(company("C"), "tax", "DE456", "DE")
    }

    @Test
    @Trait("requirement", "C8")
    fun `further numbers are in the lookup and the search finds them`() {
        val company = company()
        number(company, "vat", "DE123456")
        number(company, "dataBox", "abc123", "CZ")
        val info = w.companies.get(company.id)!!
        assertEquals(listOf("vat", "dataBox"), info.numbers.map { it.type })
        assertEquals(listOf("DE123456", "ABC123"), info.numbers.map { it.value })
        for (text in listOf("123456", "DE123456", "abc 123")) {
            assertEquals(listOf(company.id), w.companies.search(text, 10, false).map { it.id }, text)
        }
    }

    @Test
    @Trait("requirement", "C6")
    @Trait("requirement", "C8")
    @Trait("requirement", "D3")
    fun `erasure frees the tax number and removes the further numbers`() {
        val company = company("A", "12345678")
        number(company, "tax", "111")
        w.erasure.eraseCompany(company.id, w.none)
        assertNull(company.taxKey)
        assertNull(company.taxClaim)
        assertEquals(0, company.numbers.size)
        val next = company("B", "12345678")
        number(next, "tax", "111")
        assertEquals("Parties.Company.Erased", code { number(company, "tax", "2") })
    }

    private fun membership(
        personId: UUID,
        companyId: UUID,
        position: String? = "Director",
    ) = w.memberships.create(
        CreateMembership(
            companyId,
            personId,
            w.names
                .seed()
                .first()
                .id,
            LocalDate.of(2026, 1, 1),
            position,
        ),
    )

    @Test
    @Trait("requirement", "D6")
    fun `erasing a person clears the positions of their memberships, current and ended`() {
        val company = company()
        val person = w.people.create(CreatePerson("Jan", "Novak"))
        val ended = membership(person.id, company.id)
        w.memberships.end(ended.id, EndMembership(LocalDate.of(2026, 1, 31)), w.none)
        val current =
            w.memberships.create(
                CreateMembership(
                    company.id,
                    person.id,
                    w.names
                        .seed()
                        .last()
                        .id,
                    LocalDate.of(2026, 1, 1),
                    "Buyer",
                ),
            )
        val other = membership(w.people.create(CreatePerson("Eva", "Kral")).id, company.id, "Cook")
        val versions = listOf(ended.version, current.version)
        val events = w.events.size
        w.erasure.erasePerson(person.id, w.none)
        assertEquals(listOf(null, null), listOf(ended.position, current.position))
        assertNotEquals(versions[0], ended.version)
        assertNotEquals(versions[1], current.version)
        assertEquals("Cook", other.position)
        assertEquals(2, w.events.drop(events).count { it == "parties.membership.updated" })
    }

    @Test
    @Trait("requirement", "D6")
    fun `erasing the company of a natural person clears the positions of the person`() {
        val person = w.people.create(CreatePerson("Jan", "Novak"))
        val own = w.companies.create(CreateCompany("Jan Novak", "naturalPerson", personId = person.id))
        val membership = membership(person.id, company().id)
        w.erasure.eraseCompany(own.id, w.none)
        assertNull(membership.position)
    }

    @Test
    @Trait("requirement", "D6")
    fun `a position is not written for an erased person, the membership still ends`() {
        val person = w.people.create(CreatePerson("Jan", "Novak"))
        val membership = membership(person.id, company().id)
        w.erasure.erasePerson(person.id, w.none)
        assertEquals("Parties.Person.Erased", code { w.memberships.update(membership.id, mapOf("position" to "Boss"), w.none) })
        w.memberships.update(membership.id, mapOf("position" to null), w.none)
        w.memberships.end(membership.id, EndMembership(LocalDate.of(2026, 3, 31)), w.none)
        assertNull(membership.position)
    }

    @Test
    @Trait("requirement", "K5")
    @Trait("requirement", "K6")
    fun `the writer creates with the id of the caller, and a repeat changes nothing`() {
        val personId = UUID(1, 1)
        val companyId = UUID(1, 2)
        val membershipId = UUID(1, 3)
        val person = w.writer.createPerson(personId, NewPerson("Jan", "Novak"))
        val company = w.writer.createCompany(companyId, NewCompany("Jan Novak", "naturalPerson", personId = personId))
        val membership =
            w.writer.createMembership(
                membershipId,
                NewMembership(companyId, personId, "contact", LocalDate.of(2026, 1, 1), "Owner"),
            )
        assertEquals(listOf(personId, companyId, membershipId), listOf(person.id, company.id, membership.id))
        assertEquals("contact", membership.relationshipCode)
        val events = w.events.size
        // whatever the other arguments are, even ones a create refuses
        assertEquals(person, w.writer.createPerson(personId, NewPerson(null, null)))
        assertEquals(company, w.writer.createCompany(companyId, NewCompany(null, null)))
        assertEquals(
            membership,
            w.writer.createMembership(membershipId, NewMembership(UUID(0, 0), UUID(0, 0), "nothing", LocalDate.of(2000, 1, 1))),
        )
        assertEquals(events, w.events.size)
    }

    @Test
    @Trait("requirement", "K7")
    fun `each create of the writer stands by itself, and a half done sequence is finished by repeating it`() {
        val person = UUID(3, 1)
        val membership = NewMembership(UUID(3, 2), person, "contact", LocalDate.of(2026, 1, 1))
        w.writer.createPerson(person, NewPerson("Eva", "Kral"))
        // the company does not exist yet: the membership is refused, and the person stays
        assertFailsWith<ValidationException> { w.writer.createMembership(UUID(3, 3), membership) }
        assertEquals(1, w.peopleStore.rows.size)
        w.writer.createPerson(person, NewPerson("Eva", "Kral"))
        w.writer.createCompany(UUID(3, 2), NewCompany("Acme", "legalEntity"))
        assertEquals(UUID(3, 3), w.writer.createMembership(UUID(3, 3), membership).id)
        assertEquals(1, w.peopleStore.rows.size)
    }

    @Test
    @Trait("requirement", "K5")
    fun `the writer refuses what the operations refuse, and the nil id`() {
        val nil = UUID(0, 0)
        assertEquals("Parties.Writer.IdRequired", code { w.writer.createPerson(nil, NewPerson("A", "B")) })
        assertEquals("Parties.Writer.IdRequired", code { w.writer.createCompany(nil, NewCompany("A", "legalEntity")) })
        assertEquals(
            "Parties.Writer.IdRequired",
            code { w.writer.createMembership(nil, NewMembership(nil, nil, "contact", LocalDate.of(2026, 1, 1))) },
        )
        w.writer.createCompany(UUID(2, 1), NewCompany("A", "legalEntity", taxNumber = "1", country = "CZ"))
        assertEquals(
            "Parties.Company.TaxNumberExists",
            code { w.writer.createCompany(UUID(2, 2), NewCompany("B", "legalEntity", taxNumber = "CZ1", country = "CZ")) },
        )
        assertEquals(
            "Parties.Membership.RelationshipNameNotFound",
            code { w.writer.createMembership(UUID(2, 3), NewMembership(UUID(2, 1), UUID(2, 4), "nothing", LocalDate.of(2026, 1, 1))) },
        )
    }
}
