package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.ValidationException
import java.time.LocalDate
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MembershipServiceTest {
    private val w = World()
    private val company = w.companies.create(CreateCompany("Acme", "legalEntity"))
    private val jan = w.people.create(CreatePerson("Jan", "Nowak"))
    private val employee: UUID get() =
        w.names
            .seed()
            .first { it.code == "employee" }
            .id
    private val day = LocalDate.parse("2026-01-01")

    private fun link(
        person: UUID = jan.id,
        from: String = "2026-01-01",
        to: String? = null,
        manager: UUID? = null,
    ) = w.memberships.create(
        CreateMembership(
            company.id,
            person,
            w.names
                .seed()
                .first {
                    it.code == "employee"
                }.id,
            LocalDate.parse(from),
            "Dev",
            to?.let(LocalDate::parse),
            manager,
        ),
    )

    private fun codes(block: () -> Unit): List<String> = assertFailsWith<ValidationException> { block() }.items.map { it.code.value }

    @Test
    @Trait("requirement", "R2")
    fun `the starting set is added once, by the first write or by the call`() {
        link()
        assertEquals(listOf("accountant", "contact", "director", "employee", "owner"), w.names.list(false).map { it.code })
        assertEquals(5, w.names.seed().size)
        assertEquals(
            mapOf("en" to "Owner"),
            w.names
                .list(false)
                .first { it.code == "owner" }
                .texts,
        )
    }

    @Test
    @Trait("requirement", "M2")
    fun `memberships of the same person and role must not overlap`() {
        link(from = "2026-01-01", to = "2026-06-30")
        assertEquals(listOf("Parties.Membership.Overlaps"), codes { link(from = "2026-06-30") })
        link(from = "2026-07-01")
        assertEquals(
            listOf("Eolent.Validation.Invalid"),
            codes { link(from = "2026-08-01", to = "2026-07-01", person = UUID.randomUUID()) },
        )
    }

    @Test
    @Trait("requirement", "M2a")
    fun `a namesake cannot hold the same role at the same time unless confirmed different`() {
        link()
        val other = w.people.create(CreatePerson("Jan", "Nowak", confirmDistinct = true))
        // confirmed different at creation: allowed
        link(person = other.id)
        val third = w.people.create(CreatePerson("Eva", "Kral"))
        w.peopleStore.rows.getValue(third.id).apply {
            firstName = "Jan"
            lastName = "Nowak"
            nameKey = "jan nowak"
        }
        assertEquals(listOf("Parties.Membership.NamesakeHoldsTheRole"), codes { link(person = third.id) })
    }

    @Test
    @Trait("requirement", "M1")
    fun `a company, a person and a name must exist and be active`() {
        val deactivated = w.companies.create(CreateCompany("Old", "legalEntity")).also { w.companies.deactivate(it.id, w.none) }
        assertEquals(
            listOf("Parties.Membership.CompanyNotActive"),
            codes { w.memberships.create(CreateMembership(deactivated.id, jan.id, employee, day)) },
        )
        assertEquals(
            listOf("Parties.Membership.PersonNotFound"),
            codes {
                w.memberships.create(
                    CreateMembership(
                        company.id,
                        UUID(5, 5),
                        w.names
                            .seed()
                            .first()
                            .id,
                        day,
                    ),
                )
            },
        )
        assertEquals(listOf("Eolent.Validation.Required"), codes { w.memberships.create(CreateMembership(company.id, jan.id, null, day)) })
    }

    @Test
    @Trait("requirement", "M3")
    @Trait("requirement", "M4")
    @Trait("requirement", "M5")
    fun `the manager is in the same company and the tree has no cycle`() {
        val boss = link()
        val eva = w.people.create(CreatePerson("Eva", "Kral"))
        val report = link(person = eva.id, manager = boss.id)
        assertEquals(listOf(boss.id), w.memberships.managerChain(report).map { it.id })
        assertEquals(
            listOf("Parties.Membership.ReportsToItsSubordinate"),
            codes {
                w.memberships.update(
                    boss.id,
                    mapOf("reportsToMembershipId" to report.id.toString()),
                    w.none,
                )
            },
        )
        assertEquals(
            listOf("Parties.Membership.ReportsToItself"),
            codes {
                w.memberships.update(
                    boss.id,
                    mapOf("reportsToMembershipId" to boss.id.toString()),
                    w.none,
                )
            },
        )
        assertEquals(
            listOf("Parties.Membership.ManagerNotInCompany"),
            codes {
                w.memberships.update(
                    boss.id,
                    mapOf("reportsToMembershipId" to UUID(3, 3).toString()),
                    w.none,
                )
            },
        )
        assertEquals(listOf(report.id), w.memberships.directReports(boss, day, false).map { it.id })
    }

    @Test
    @Trait("requirement", "M6")
    fun `a membership with subordinates in force cannot end, and can be reopened`() {
        val boss = link()
        val eva = w.people.create(CreatePerson("Eva", "Kral"))
        val report = link(person = eva.id, manager = boss.id)
        assertEquals(
            listOf("Parties.Membership.HasCurrentSubordinates"),
            codes {
                w.memberships.end(boss.id, EndMembership(LocalDate.parse("2026-03-01")), w.none)
            },
        )
        w.memberships.end(report.id, EndMembership(LocalDate.parse("2026-02-28")), w.none)
        w.memberships.end(boss.id, EndMembership(LocalDate.parse("2026-03-01")), w.none)
        assertEquals(2, w.events.count { it == "parties.membership.ended" })
        assertTrue(boss.validTo != null)
        w.memberships.reopen(boss.id, w.none)
        assertEquals(null, boss.validTo)
        assertEquals(
            listOf("Eolent.Validation.Invalid"),
            codes {
                w.memberships.end(boss.id, EndMembership(LocalDate.parse("2025-01-01")), w.none)
            },
        )
    }

    @Test
    @Trait("requirement", "M6")
    fun `nobody is put or kept under a membership that ends before theirs`() {
        val boss = link()
        w.memberships.end(boss.id, EndMembership(LocalDate.parse("2026-06-30")), w.none)
        val eva = w.people.create(CreatePerson("Eva", "Kral"))
        val ended = listOf("Parties.Membership.ManagerEnded")

        assertEquals(ended, codes { link(person = eva.id, manager = boss.id) })
        assertEquals(ended, codes { link(person = eva.id, to = "2026-07-01", manager = boss.id) })
        val report = link(person = eva.id, to = "2026-06-30", manager = boss.id)

        assertEquals(ended, codes { w.memberships.end(report.id, EndMembership(LocalDate.parse("2026-07-01")), w.none) })
        assertEquals(ended, codes { w.memberships.reopen(report.id, w.none) })
        w.memberships.end(report.id, EndMembership(LocalDate.parse("2026-05-31")), w.none)

        val petr = w.people.create(CreatePerson("Petr", "Maly"))
        val free = link(person = petr.id)
        assertEquals(
            ended,
            codes { w.memberships.update(free.id, mapOf("reportsToMembershipId" to boss.id.toString()), w.none) },
        )
    }

    @Test
    @Trait("requirement", "D2")
    fun `deactivating a company or a person leaves the memberships as they are`() {
        val membership = link()
        val version = membership.version

        w.companies.deactivate(company.id, w.none)
        w.people.deactivate(jan.id, w.none)

        val kept = w.memberships.getRequired(membership.id)
        assertEquals(null, kept.validTo)
        assertEquals(version, kept.version)
        assertEquals(listOf(membership.id), w.memberships.hierarchy(company.id, day, false).map { it.id })
        assertEquals(listOf(membership.id), w.memberships.getForPerson(jan.id, day).map { it.id })
    }

    @Test
    @Trait("requirement", "M7")
    fun `reads show what is in force on a day, or the history`() {
        val past = link(from = "2025-01-01", to = "2025-12-31")
        val current = link(from = "2026-01-01")
        assertEquals(listOf(current.id), w.memberships.hierarchy(company.id, LocalDate.parse("2026-02-01"), false).map { it.id })
        assertEquals(listOf(past.id, current.id), w.memberships.hierarchy(company.id, null, true).map { it.id })
        assertEquals(listOf("employee"), w.memberships.getForPerson(jan.id, LocalDate.parse("2026-02-01")).map { it.relationshipCode })
    }

    @Test
    @Trait("requirement", "R1")
    fun `relationship names have unique codes, texts per language and can be deactivated`() {
        val name = w.names.create(CreateRelationshipName("partner", mapOf("EN" to "Partner")))
        assertEquals(mapOf("en" to "Partner"), name.texts)
        assertEquals(
            listOf("Parties.RelationshipName.CodeExists"),
            codes {
                w.names.create(
                    CreateRelationshipName(
                        "partner",
                        mapOf("en" to "x"),
                    ),
                )
            },
        )
        assertEquals(listOf("Eolent.Validation.Invalid"), codes { w.names.create(CreateRelationshipName("Bad Code", mapOf("en" to "x"))) })
        w.names.rename(name.id, mapOf("cs" to "Partner CZ"), w.none)
        w.names.rename(name.id, mapOf("en" to null), w.none)
        assertEquals(mapOf("cs" to "Partner CZ"), name.texts)
        assertEquals(listOf("Eolent.Validation.Required"), codes { w.names.rename(name.id, mapOf("cs" to null), w.none) })
        w.names.deactivate(name.id, w.none)
        assertEquals(
            listOf("Parties.Membership.RelationshipNameNotActive"),
            codes {
                w.memberships.create(CreateMembership(company.id, jan.id, name.id, day))
            },
        )
    }
}
