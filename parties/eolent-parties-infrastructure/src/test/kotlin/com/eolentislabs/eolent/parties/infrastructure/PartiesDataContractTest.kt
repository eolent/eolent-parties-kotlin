package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.persistence.UniqueViolationException
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.kernel.tenancy.TenantRequiredException
import com.eolentislabs.eolent.parties.application.CreateAddress
import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreateCompanyNumber
import com.eolentislabs.eolent.parties.application.CreateMembership
import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.parties.application.EndMembership
import com.eolentislabs.eolent.parties.contracts.NewCompany
import com.eolentislabs.eolent.parties.domain.Company
import org.junit.jupiter.api.BeforeEach
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.sql.Timestamp
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the database enforces for the module (hub docs/erd/parties.md), and the use cases on it: every database of the CI
 * matrix runs this contract.
 */
@SpringBootTest(classes = [PartiesTestApp::class])
class PartiesDataContractTest
    @Autowired
    constructor(
        private val stores: PartiesStores,
        private val unit: UnitOfWork,
        ids: IdGenerator,
        private val jdbc: JdbcTemplate,
    ) {
        private val s = PartiesServices(stores, unit, ids, Clock.systemUTC())
        private val tenantA = UUID.randomUUID()
        private val tenantB = UUID.randomUUID()

        companion object {
            private const val ROUNDS = 5

            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PartiesDatabase.register(registry)
        }

        @BeforeEach
        fun clear() {
            // MySQL checks the manager's key row by row, so the lines of report go first.
            jdbc.update("update parties_membership set reports_to_membership_id = null")
            listOf(
                "parties_legacy_tombstone",
                "parties_membership",
                "parties_relationship_name_text",
                "parties_relationship_name",
                "parties_person_distinct_pair",
                "parties_company_address",
                "parties_company_number",
                "parties_company",
                "parties_person",
            ).forEach { jdbc.update("delete from $it") }
        }

        private fun <T> inA(block: () -> T): T = TenantContext.inTenant(tenantA) { block() }

        private fun bind(id: UUID) = PartiesDatabase.bind(id)

        private fun company(
            name: String = "Acme",
            registration: String? = null,
        ): Company = s.companies.create(CreateCompany(name, "legalEntity", registration, null, registration?.let { "CZ" }))

        private fun codes(block: () -> Unit) = assertFailsWith<ValidationException> { block() }.items.map { it.code.value }

        @Test
        fun `a company and its addresses are stored and read back`() =
            inA {
                val created = company(registration = "123 45")
                s.companies.addAddress(created.id, CreateAddress("postal", "Main 1", city = "Praha", country = "cz"), {})
                s.companies.addAddress(created.id, CreateAddress("delivery", "Side 2", city = "Brno", country = "CZ", isPrimary = true), {})
                val read = s.companies.getRequired(created.id)
                assertEquals("12345", read.registrationNumber)
                assertEquals(listOf("Main 1", "Side 2"), read.addresses.map { it.line1 })
                assertEquals("Side 2", read.primaryAddress!!.line1)
                assertEquals(
                    1,
                    jdbc.queryForObject("select count(*) from parties_company_address where primary_marker is not null", Int::class.java),
                )
                assertEquals(read.version, s.companies.getRequired(created.id).version)
            }

        @Test
        @Trait("requirement", "C5")
        fun `a tenant sees only its own rows, and no tenant is an error`() {
            val id = inA { company().id }
            assertEquals(
                1,
                inA {
                    s.companies
                        .list(10, null, true)
                        .items.size
                },
            )
            TenantContext.inTenant(tenantB) {
                assertNull(s.companies.get(id))
                assertEquals(0, s.companies.count(true))
                assertTrue(s.companies.searchCompanies("acme", 5, true).isEmpty())
            }
            assertFailsWith<TenantRequiredException> { s.companies.list(10, null, true) }
        }

        @Test
        fun `a registration number is unique per country within a tenant and the same number may exist in another tenant`() {
            inA {
                company(registration = "111")
                assertEquals(listOf("Parties.Company.RegistrationNumberExists"), codes { company("Other", "111") })
            }
            TenantContext.inTenant(tenantB) { company(registration = "111") }
        }

        @Test
        fun `the database refuses a duplicate that the checks missed, naming the index`() {
            inA { company(registration = "222") }
            val failure =
                assertFailsWith<UniqueViolationException> {
                    inA {
                        // A request that passed the check before the other one committed: the index refuses the insert.
                        unit.run {
                            val twin = Company(UUID.randomUUID(), Instant.now())
                            twin.name = "Twin"
                            twin.country = "CZ"
                            twin.registrationNumber = "222"
                            twin.version = "e"
                            stores.companies.add(twin)
                        }
                    }
                }
            assertTrue("registration" in failure.constraintName.orEmpty(), "${failure.constraintName}")
        }

        @Test
        fun `a person has a unique e-mail, a normalised name and distinct pairs in both directions`() =
            inA {
                val a = s.people.create(CreatePerson("Jan", "Nowak", email = "A@Example.com"))
                assertEquals(
                    listOf("Parties.Person.EmailExists"),
                    codes { s.people.create(CreatePerson("Eva", "K", email = "a@example.com")) },
                )
                assertEquals(listOf("Parties.Person.NameExists"), codes { s.people.create(CreatePerson("NOWAK", "Ján")) })
                // a refused create leaves no row behind (the person is stored before the namesake check, then rolled back)
                assertEquals(1, jdbc.queryForObject("select count(*) from parties_person", Int::class.java))
                val b = s.people.create(CreatePerson("Nowak", "Jan", confirmDistinct = true))
                assertEquals(2, jdbc.queryForObject("select count(*) from parties_person_distinct_pair", Int::class.java))
                s.erasure.erasePerson(a.id) {}
                assertEquals(0, jdbc.queryForObject("select count(*) from parties_person_distinct_pair", Int::class.java))
                assertTrue(s.people.getRequired(b.id).isActive)
            }

        @Test
        fun `at most one primary address per company, and removing the primary promotes the oldest`() =
            inA {
                val c = company()
                repeat(3) { s.companies.addAddress(c.id, CreateAddress("postal", "A$it", city = "X", country = "CZ"), {}) }
                val primary = s.companies.getRequired(c.id).primaryAddress!!
                s.companies.removeAddress(c.id, primary.id) {}
                val after = s.companies.getRequired(c.id)
                assertEquals(1, after.addresses.count { it.isPrimary })
                assertEquals("A1", after.primaryAddress!!.line1)
                val second = after.addresses.first { !it.isPrimary }
                assertFailsWith<Exception> {
                    jdbc.update("update parties_company_address set primary_marker = true where id = ?", bind(second.id))
                }
            }

        @Test
        fun `the database keeps memberships inside their tenant, their company and their period`() {
            val (company, person, name) =
                inA {
                    val c = company()
                    val p = s.people.create(CreatePerson("Jan", "Nowak"))
                    Triple(
                        c.id,
                        p.id,
                        s.names
                            .seed()
                            .first()
                            .id,
                    )
                }
            val now = Timestamp.from(Instant.now())

            fun insert(
                tenant: UUID,
                company: UUID,
                person: UUID,
                name: UUID,
                from: String,
                to: String?,
                manager: UUID? = null,
            ) = jdbc.update(
                "insert into parties_membership (id, tenant_id, company_id, person_id, relationship_name_id, valid_from, valid_to, " +
                    "reports_to_membership_id, etag, created_at, updated_at, lock_version) values (?, ?, ?, ?, ?, ?, ?, ?, 'e', ?, ?, 0)",
                bind(UUID.randomUUID()),
                bind(tenant),
                bind(company),
                bind(person),
                bind(name),
                LocalDate.parse(from),
                to?.let(LocalDate::parse),
                manager?.let(::bind),
                now,
                now,
            )
            // the period
            assertFailsWith<Exception> { insert(tenantA, company, person, name, "2026-02-01", "2026-01-01") }
            // another tenant's records cannot be referenced
            assertFailsWith<Exception> { insert(tenantB, company, person, name, "2026-01-01", null) }
            insert(tenantA, company, person, name, "2026-01-01", null)
            // a manager of another company
            val other = inA { company("Other").id }
            val boss =
                inA {
                    s.memberships
                        .getForCompany(company)
                        .single()
                        .id
                }
            // MySQL 9.7.4 does not enforce this self-referencing composite key, checked on a table with the migration's shape and
            // foreign_key_checks = 1: `foreign key (tenant_id, company_id, boss) references m (tenant_id, company_id, id)` accepts
            // `insert into m values (.., tenant, company, 'a boss that does not exist')`, while the same key on a second table is refused
            // with error 1452. The guard on MySQL is the application check (PRD M3), asserted on every database in the hierarchy test.
            if (!PartiesDatabase.isMySql) {
                assertFailsWith<Exception> {
                    insert(
                        tenantA,
                        other,
                        person,
                        name,
                        "2026-01-01",
                        null,
                        manager = boss,
                    )
                }
            }
        }

        @Test
        fun `the hierarchy, the overlap rules and ending a membership work on real rows`() =
            inA {
                val c = company()
                val names = s.names.seed()
                val employee = names.first { it.code == "employee" }.id
                val jan = s.people.create(CreatePerson("Jan", "Nowak"))
                val eva = s.people.create(CreatePerson("Eva", "Kral"))
                val boss = s.memberships.create(CreateMembership(c.id, jan.id, employee, LocalDate.parse("2026-01-01"), "CEO"))
                val report =
                    s.memberships.create(
                        CreateMembership(c.id, eva.id, employee, LocalDate.parse("2026-01-01"), reportsToMembershipId = boss.id),
                    )
                // a manager of another company: the application check (PRD M3) refuses it on every database, through the real stores
                val other = company("Other")
                assertEquals(
                    listOf("Parties.Membership.ManagerNotInCompany"),
                    codes {
                        s.memberships.create(
                            CreateMembership(other.id, jan.id, employee, LocalDate.parse("2026-01-01"), reportsToMembershipId = boss.id),
                        )
                    },
                )
                assertEquals(
                    listOf("Parties.Membership.Overlaps"),
                    codes { s.memberships.create(CreateMembership(c.id, jan.id, employee, LocalDate.parse("2026-05-01"))) },
                )
                assertEquals(listOf(boss.id), s.memberships.managerChain(report).map { it.id })
                assertEquals(
                    listOf("Parties.Membership.HasCurrentSubordinates"),
                    codes { s.memberships.end(boss.id, EndMembership(LocalDate.parse("2026-06-30")), {}) },
                )
                s.memberships.end(report.id, EndMembership(LocalDate.parse("2026-06-30")), {})
                s.memberships.end(boss.id, EndMembership(LocalDate.parse("2026-06-30")), {})
                assertEquals(
                    2,
                    s.memberships.count(
                        com.eolentislabs.eolent.parties.application
                            .MembershipFilter(c.id, null, null, null),
                    ),
                )
                assertEquals(
                    0,
                    s.memberships.count(
                        com.eolentislabs.eolent.parties.application
                            .MembershipFilter(c.id, null, null, LocalDate.parse("2026-07-01")),
                    ),
                )
                s.memberships.reopen(boss.id) {}
                assertNull(s.memberships.getRequired(boss.id).validTo)
            }

        @Test
        fun `a person with the longest first and last name is stored with the whole name key`() =
            inA {
                val person = s.people.create(CreatePerson("a".repeat(100), "b".repeat(100)))
                assertEquals(
                    201,
                    s.people
                        .getRequired(person.id)
                        .nameKey.length,
                )
                assertEquals(
                    201,
                    jdbc.queryForObject("select max(length(name_key)) from parties_person where id = ?", Int::class.java, bind(person.id)),
                )
            }

        @Test
        fun `the linked companies of a page of people are found in one query`() =
            inA {
                val jan = s.people.create(CreatePerson("Jan", "Nowak"))
                val eva = s.people.create(CreatePerson("Eva", "Svobodova"))
                val c = s.companies.create(CreateCompany("Jan Nowak", "naturalPerson"))
                s.companies.update(c.id, mapOf("personId" to jan.id.toString()), {})
                assertEquals(mapOf(jan.id to c.id), s.people.findLinkedCompanies(listOf(jan.id, eva.id)))
                assertEquals(emptyMap(), s.people.findLinkedCompanies(emptyList()))
            }

        @Test
        fun `erasure keeps the id and the memberships, removes the facts and leaves a tombstone`() =
            inA {
                val person = s.people.create(CreatePerson("Jan", "Nowak", email = "j@example.com"))
                val c = s.companies.create(CreateCompany("Jan Nowak", "naturalPerson"))
                s.companies.update(c.id, mapOf("personId" to person.id.toString()), {})
                s.companies.addAddress(c.id, CreateAddress("postal", "Main 1", city = "Praha", country = "CZ"), {})
                s.memberships.create(
                    CreateMembership(
                        c.id,
                        person.id,
                        s.names
                            .seed()
                            .first()
                            .id,
                        LocalDate.parse("2026-01-01"),
                    ),
                )
                jdbc.update("update parties_person set legacy_id = 'old:1' where id = ?", bind(person.id))
                s.erasure.erasePerson(person.id) {}
                val erasedCompany = s.companies.getRequired(c.id)
                assertTrue(erasedCompany.isErased)
                assertNull(erasedCompany.personId)
                assertTrue(erasedCompany.addresses.isEmpty())
                assertEquals(1, s.memberships.getForPerson(person.id).size)
                assertEquals(null, s.people.getRequired(person.id).email)
                assertEquals(1, jdbc.queryForObject("select count(*) from parties_legacy_tombstone", Int::class.java))
            }

        @Test
        fun `lists page newest first with a count, and searches find by name, number and e-mail`() =
            inA {
                val all =
                    (1..5).map {
                        s.companies.create(
                            CreateCompany("Firma $it", "legalEntity", "10$it", null, "CZ", "f$it@Example.com"),
                        )
                    }
                val first = s.companies.list(2, null, false)
                assertEquals(all.takeLast(2).reversed().map { it.id }, first.items.map { it.id })
                assertTrue(first.hasMore)
                val second =
                    s.companies.list(
                        2,
                        com.eolentislabs.eolent.parties.application
                            .ListPosition(first.items.last().createdAt, first.items.last().id),
                        false,
                    )
                assertEquals(all.subList(1, 3).reversed().map { it.id }, second.items.map { it.id })
                assertEquals(5, s.companies.count(false))
                assertEquals(1, s.companies.searchCompanies("firma 3", 10, false).size)
                assertEquals(1, s.companies.searchCompanies("104", 10, false).size)
                assertEquals(1, s.companies.searchCompanies("F2@example.com", 10, false).size)
                assertEquals(0, s.companies.searchCompanies("100%", 10, false).size)
                val people = listOf("Anna Zed", "Bob Zed").map { it.split(' ').let { (f, l) -> s.people.create(CreatePerson(f, l)) } }
                assertEquals(2, s.people.searchPeople("zed", 10, false).size)
                assertEquals(1, s.people.searchPeople("bob z", 10, false).size)
                assertEquals(people.size, s.people.count(false).toInt())
                // a word of the text must match the name: a person with an e-mail is not found by another's name
                s.people.create(CreatePerson("Eva", "Kral", email = "eva@example.com"))
                assertEquals(0, s.people.searchPeople("kral jan", 10, false).size)
                assertEquals(1, s.people.searchPeople("eva@example.com", 10, false).size)
            }

        @Test
        fun `relationship names have unique codes and a text per language`() =
            inA {
                val seeded = s.names.seed()
                assertEquals(5, seeded.size)
                assertEquals(5, s.names.seed().size)
                val partner =
                    s.names.create(
                        com.eolentislabs.eolent.parties.application.CreateRelationshipName(
                            "partner",
                            mapOf("en" to "Partner"),
                        ),
                    )
                s.names.rename(partner.id, mapOf("cs" to "Partner CZ", "en" to null), {})
                assertEquals(mapOf("cs" to "Partner CZ"), s.names.getRequired(partner.id).texts)
                assertEquals(
                    listOf("Parties.RelationshipName.CodeExists"),
                    codes {
                        s.names.create(
                            com.eolentislabs.eolent.parties.application
                                .CreateRelationshipName("partner", mapOf("en" to "x")),
                        )
                    },
                )
            }

        // Two requests of one tenant at the same moment; each answer is the error code, or null for success.
        private fun race(
            first: () -> Unit,
            second: () -> Unit,
        ): List<String?> {
            val pool = Executors.newFixedThreadPool(2)
            val barrier = CyclicBarrier(2)
            try {
                return listOf(first, second)
                    .map { work ->
                        pool.submit(
                            Callable {
                                barrier.await()
                                try {
                                    inA { work() }
                                    null
                                } catch (refused: ValidationException) {
                                    refused.items
                                        .single()
                                        .code.value
                                }
                            },
                        )
                    }.map { it.get(60, TimeUnit.SECONDS) }
            } finally {
                pool.shutdown()
            }
        }

        private fun assertOneWins(
            outcomes: List<String?>,
            vararg refusals: String,
        ) {
            assertEquals(1, outcomes.count { it == null }, "$outcomes")
            assertTrue(outcomes.filterNotNull().single() in refusals, "$outcomes")
        }

        private fun taxed(number: String) {
            s.companies.create(CreateCompany("Racer $number", "legalEntity", taxNumber = number, country = "CZ"))
        }

        @Test
        @Trait("requirement", "C6")
        fun `two companies with one tax number at once, only one is created`() {
            repeat(ROUNDS) { i ->
                assertOneWins(
                    race({ taxed("10$i") }, { taxed("CZ10$i") }),
                    "Parties.Company.TaxNumberExists",
                    "Parties.Company.TaxNumberRaced",
                )
            }
            assertEquals(ROUNDS, inA { s.companies.count(true) }.toInt())
        }

        @Test
        @Trait("requirement", "C8")
        fun `one number added to two companies at once, and two of a type to one, only one is kept`() {
            repeat(ROUNDS) { i ->
                val (a, b) = inA { company("A$i").id to company("B$i").id }

                fun add(
                    company: UUID,
                    type: String,
                    value: String,
                ) {
                    s.companies.addNumber(company, CreateCompanyNumber(type, value, "DE"), {})
                }
                assertOneWins(
                    race({ add(a, "eori", "E$i") }, { add(b, "eori", "E$i") }),
                    "Parties.Company.NumberExists",
                    "Parties.Company.NumberRaced",
                )
                val refusals = arrayOf("Parties.Company.NumberTypeExists", "Parties.Company.NumberTypeRaced")
                val outcomes = race({ add(a, "tax", "T$i") }, { add(a, "tax", "U$i") })
                assertOneWins(outcomes, *refusals)
            }
        }

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "C6")
        @Trait("requirement", "C8")
        fun `a vat number and the same tax number at once, only one is kept`() {
            repeat(ROUNDS) { i ->
                val other = inA { company("Holder $i").id }
                assertOneWins(
                    race(
                        { taxed("CZ77$i") },
                        { s.companies.addNumber(other, CreateCompanyNumber("vat", "CZ77$i", "CZ"), {}) },
                    ),
                    "Parties.Company.TaxNumberExists",
                    "Parties.Company.TaxNumberRaced",
                )
            }
        }

        @Test
        @Trait("requirement", "C6")
        @Trait("requirement", "C8")
        fun `the indexes compare exactly, allow many nulls and refuse a second holder`() {
            inA {
                val a = company("A")
                val b = company("B")
                val c = company("C")

                fun claim(
                    id: UUID,
                    value: String?,
                ) = jdbc.update("update parties_company set tax_claim = ? where id = ?", value, bind(id))
                claim(a.id, "CZ1a")
                claim(b.id, "CZ1A")
                claim(c.id, null)
                assertFailsWith<Exception> { claim(c.id, "CZ1a") }
                // "other" numbers have no scope: any number of them, with one value
                repeat(2) {
                    s.companies.addNumber(a.id, CreateCompanyNumber("other", "1", "CZ"), {})
                    s.companies.addNumber(b.id, CreateCompanyNumber("other", "1", "CZ"), {})
                }
                // a number without a country is still unique
                s.companies.addNumber(a.id, CreateCompanyNumber("lei", "L1"), {})
                assertEquals(
                    listOf("Parties.Company.NumberExists"),
                    codes { s.companies.addNumber(b.id, CreateCompanyNumber("lei", "l 1"), {}) },
                )
                assertEquals(
                    3,
                    s.companies
                        .getRequired(a.id)
                        .numbers.size,
                )
            }
        }

        @Test
        @Trait("requirement", "C6")
        @Trait("requirement", "C8")
        fun `duplicates and further numbers are filtered and searched in the database, within the tenant`() {
            TenantContext.inTenant(tenantB) { taxed("1") }
            inA {
                val first = s.companies.create(CreateCompany("A", "legalEntity", taxNumber = "1", country = "CZ"))
                val twin = s.companies.create(CreateCompany("B", "legalEntity", taxNumber = "2", country = "CZ"))
                assertEquals(0, s.companies.count(true, true))
                jdbc.update("update parties_company set tax_key = 'CZ1', tax_claim = null where id = ?", bind(twin.id))
                assertEquals(2, s.companies.count(true, true))
                assertEquals(
                    setOf(first.id, twin.id),
                    s.companies
                        .list(10, null, true, true)
                        .items
                        .map { it.id }
                        .toSet(),
                )
                assertEquals(listOf(first.id, twin.id), s.companies.searchCompanies("CZ 1", 10, false, true).map { it.id })
                s.companies.addNumber(first.id, CreateCompanyNumber("vat", "DE5556", "DE"), {})
                s.companies.addNumber(twin.id, CreateCompanyNumber("tax", "42", "DE"), {})
                assertEquals(listOf(first.id), s.companies.searchCompanies("5556", 10, false).map { it.id })
                assertEquals(listOf(twin.id), s.companies.searchCompanies("4 2", 10, false).map { it.id })
                assertEquals("Parties.Company.TaxNumberExists", codes { taxed("DE5556") }.single())
            }
        }

        @Test
        @Trait("requirement", "C8")
        @Trait("requirement", "D3")
        fun `a number is changed and removed in the database, and erasure removes what is left`() =
            inA {
                val c = company()
                s.companies.addNumber(c.id, CreateCompanyNumber("tax", "1", "DE"), {})
                s.companies.addNumber(c.id, CreateCompanyNumber("eori", "2", "DE"), {})
                val (tax, eori) =
                    s.companies
                        .getRequired(c.id)
                        .numbers
                        .map { it.id }
                s.companies.updateNumber(c.id, tax, mapOf("value" to "9", "country" to "AT"), {})
                assertEquals(
                    "tax:AT",
                    s.companies
                        .getRequired(c.id)
                        .numbers
                        .first()
                        .uniqueScope,
                )
                s.companies.removeNumber(c.id, eori, {})
                assertEquals(
                    1,
                    s.companies
                        .getRequired(c.id)
                        .numbers.size,
                )
                s.erasure.eraseCompany(c.id) {}
                assertEquals(0, jdbc.queryForObject("select count(*) from parties_company_number", Int::class.java))
            }

        @Test
        @Trait("requirement", "D6")
        fun `erasure clears the positions in the database and gives the memberships a new version`() =
            inA {
                val person = s.people.create(CreatePerson("Jan", "Nowak"))
                val membership =
                    s.memberships.create(
                        CreateMembership(
                            company().id,
                            person.id,
                            s.names
                                .seed()
                                .first()
                                .id,
                            LocalDate.parse("2026-01-01"),
                            "Head",
                        ),
                    )
                s.erasure.erasePerson(person.id) {}
                val read = s.memberships.getRequired(membership.id)
                assertNull(read.position)
                assertNotEquals(membership.version, read.version)
            }

        @Test
        @Trait("requirement", "K5")
        @Trait("requirement", "K6")
        fun `two writer calls with one id create one record, and an id of another tenant is a conflict`() {
            repeat(ROUNDS) {
                val id = UUID.randomUUID()
                val pool = Executors.newFixedThreadPool(2)
                val barrier = CyclicBarrier(2)
                val results =
                    (1..2)
                        .map {
                            pool.submit(
                                Callable {
                                    barrier.await()
                                    inA { s.writer.createCompany(id, NewCompany("W", "legalEntity", taxNumber = "$id", country = "CZ")) }
                                },
                            )
                        }.map { it.get(60, TimeUnit.SECONDS) }
                pool.shutdown()
                assertEquals(results[0], results[1])
                assertEquals(
                    listOf("Parties.Request.Conflict"),
                    TenantContext.inTenant(tenantB) { codes { s.writer.createCompany(id, NewCompany("W", "legalEntity")) } },
                )
            }
            assertEquals(ROUNDS, inA { s.companies.count(true) }.toInt())
        }
    }
