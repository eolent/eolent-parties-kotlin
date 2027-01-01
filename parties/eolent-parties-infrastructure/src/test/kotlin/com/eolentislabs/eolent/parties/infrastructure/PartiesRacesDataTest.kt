package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreateMembership
import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.parties.application.EndMembership
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rules that span rows when two requests race (PRD X3), and the lookup of many records by their ids (K1), on the
 * database of this run. Each test works in tenants of its own.
 */
@SpringBootTest(classes = [PartiesTestApp::class])
class PartiesRacesDataTest
    @Autowired
    constructor(
        stores: PartiesStores,
        unit: UnitOfWork,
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

        private fun <T> inA(block: () -> T): T = TenantContext.inTenant(tenantA) { block() }

        private fun company(name: String) = s.companies.create(CreateCompany(name, "legalEntity"))

        private fun bind(id: UUID) = PartiesDatabase.bind(id)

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

        @Test
        @Trait("requirement", "K1")
        fun `many companies and people are got by their ids, with their state, within the tenant`() {
            val other = TenantContext.inTenant(tenantB) { company("Elsewhere").id }
            val foreign = TenantContext.inTenant(tenantB) { s.people.create(CreatePerson("Else", "Where")).id }
            inA {
                val a = company("A").id
                val b = company("B").id
                company("Not asked for")
                s.companies.deactivate(b) {}
                val companies = s.companies.getMany(listOf(a, b, other, UUID.randomUUID()))
                assertEquals(mapOf(a to true, b to false), companies.associate { it.id to (it.status == "active") })

                val jan = s.people.create(CreatePerson("Jan", "Nowak")).id
                val eva = s.people.create(CreatePerson("Eva", "Kral")).id
                s.people.create(CreatePerson("Not", "Asked"))
                val people = s.people.getMany(listOf(jan, eva, foreign, UUID.randomUUID()))
                assertEquals(setOf(jan, eva), people.map { it.id }.toSet())
                assertTrue(s.companies.getMany(emptyList()).isEmpty())
                assertTrue(s.people.getMany(emptyList()).isEmpty())
            }
        }

        // One of the two does it and the other is refused by the rule, never both.
        private fun assertAtMostOne(
            outcomes: List<String?>,
            vararg refusals: String,
        ) {
            assertTrue(outcomes.count { it == null } == 1, "$outcomes")
            assertTrue(outcomes.filterNotNull().single() in refusals, "$outcomes")
        }

        private fun employee() =
            s.names
                .seed()
                .first { it.code == "employee" }
                .id

        private fun join(
            company: UUID,
            person: UUID,
            role: UUID,
        ) = s.memberships.create(CreateMembership(company, person, role, LocalDate.parse("2026-01-01")))

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "M2")
        fun `the same membership created twice at once exists once`() {
            repeat(ROUNDS) { i ->
                val (company, person, role) =
                    inA { Triple(company("M2 $i").id, s.people.create(CreatePerson("Mtwo", "P$i")).id, employee()) }
                assertAtMostOne(
                    race({ join(company, person, role) }, { join(company, person, role) }),
                    "Parties.Membership.Overlaps",
                )
                assertEquals(1, inA { s.memberships.getForPerson(person).size })
            }
        }

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "M2a")
        fun `two namesakes given one role at once, only one holds it`() {
            repeat(ROUNDS) { i ->
                val (company, role) = inA { company("M2a $i").id to employee() }
                // Two records with one name that nobody confirmed to be two humans, as data from before may have them.
                val first = inA { s.people.create(CreatePerson("Twin", "One$i")).id }
                val second = inA { s.people.create(CreatePerson("Twin", "Two$i")).id }
                jdbc.update("update parties_person set name_key = ? where id in (?, ?)", "twin $i", bind(first), bind(second))
                assertAtMostOne(
                    race({ join(company, first, role) }, { join(company, second, role) }),
                    "Parties.Membership.NamesakeHoldsTheRole",
                )
            }
        }

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "P3")
        fun `two people with one name created at once, only one is created`() {
            repeat(ROUNDS) { i ->
                assertAtMostOne(
                    race(
                        { s.people.create(CreatePerson("Same", "Name$i")) },
                        { s.people.create(CreatePerson("Same", "Name$i")) },
                    ),
                    "Parties.Person.NameExists",
                )
            }
            assertEquals(ROUNDS, inA { s.people.count(true) }.toInt())
        }

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "M4")
        fun `two memberships pointed at each other at once make no loop`() {
            repeat(ROUNDS) { i ->
                val (first, second) =
                    inA {
                        val company = company("M4 $i").id
                        val role = employee()
                        join(company, s.people.create(CreatePerson("Loop", "A$i")).id, role).id to
                            join(company, s.people.create(CreatePerson("Loop", "B$i")).id, role).id
                    }

                fun report(
                    from: UUID,
                    to: UUID,
                ) {
                    s.memberships.update(from, mapOf("reportsToMembershipId" to to.toString())) {}
                }
                assertAtMostOne(
                    race({ report(first, second) }, { report(second, first) }),
                    "Parties.Membership.ReportsToItsSubordinate",
                )
            }
        }

        @Test
        @Trait("requirement", "X3")
        @Trait("requirement", "M6")
        fun `a manager ended while a report is added under them leaves no orphan`() {
            repeat(4 * ROUNDS) { i ->
                val (company, role, person) =
                    inA { Triple(company("M6 $i").id, employee(), s.people.create(CreatePerson("Under", "R$i")).id) }
                val boss = inA { join(company, s.people.create(CreatePerson("Boss", "B$i")).id, role).id }
                assertAtMostOne(
                    race(
                        {
                            // The create reads more before it comes to the manager: later and later ends meet it there.
                            Thread.sleep(i.toLong())
                            s.memberships.end(boss, EndMembership(LocalDate.parse("2026-06-30"))) {}
                        },
                        {
                            s.memberships.create(
                                CreateMembership(company, person, role, LocalDate.parse("2026-01-01"), reportsToMembershipId = boss),
                            )
                        },
                    ),
                    "Parties.Membership.HasCurrentSubordinates",
                    "Parties.Membership.ManagerEnded",
                )
            }
        }
    }
