package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.web.platform.OwnTokenIssuer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** What the audit log keeps of a party (PRD D3): that a fact changed, never the fact, because erasure cannot reach the log. */
@SpringBootTest(classes = [PartiesHost::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class AuditApiTest
    @Autowired
    constructor(
        client: RestTestClient,
        tokens: OwnTokenIssuer,
        dataSource: DataSource,
    ) {
        private val admin = PrincipalCaller(client, Principals.token(tokens, Principals.ADMINISTRATOR))
        private val jdbc = JdbcTemplate(dataSource)
        private val mapper = JsonMapper.builder().build()

        companion object {
            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PartiesDatabase.register(registry)
        }

        private fun ok(answer: Answer): Answer = answer.also { assertTrue(it.status in 200..299, "${it.status} ${it.body}") }

        @Test
        fun `no audit entry holds a personal fact of a party from creation to erasure`() {
            val company = createAndChangeCompany()
            val personId = createAndChangePeople()
            val membershipId = linkAndErase(company, personId)
            val entries = entries()
            assertNothingLeaks(entries)
            assertTrue(
                entries.any {
                    it.matches("Parties.Person", "create") &&
                        it
                            .get("confirmed")
                            ?.get(0)
                            ?.get("code")
                            ?.asString() == "Parties.Person.NameExists"
                },
            )
            assertSaysWhatChanged(entries, Ids(company.id, company.addressId, personId, membershipId))
        }

        @Test
        fun `a confirmed pair of namesakes is written to the audit log, without the name`() {
            val name = mapOf("firstName" to "Ottoline", "lastName" to "Marrable")
            val first = ok(admin.post("/api/v1/people", name)).id()

            // Refused without the confirmation: nothing is confirmed, so nothing is written.
            assertEquals(400, admin.post("/api/v1/people", name).status)
            assertEquals(emptyList(), pairEntries(first))

            val second = ok(admin.post("/api/v1/people", name + ("confirmDistinct" to true))).id()
            // A change to the name of a third person confirms them against both.
            val third = ok(admin.post("/api/v1/people", mapOf("firstName" to "Ottilie", "lastName" to "Marrable")))
            ok(admin.patch("/api/v1/people/${third.id()}", mapOf("firstName" to "Ottoline", "confirmDistinct" to true), third.etag))

            val entries = pairEntries(first, second, third.id())
            val pairs = entries.map { it.value("personAId") to it.value("personBId") }
            val expected =
                listOf(first to second, first to third.id(), second to third.id()).flatMap { (a, b) -> listOf(a to b, b to a) }
            assertEquals(expected.toSet(), pairs.toSet())
            assertEquals(expected.size, pairs.size, "Every row of a pair has one entry")
            for (entry in entries) {
                assertEquals("create", entry.get("kind").asString())
                assertTrue(entry.get("resource").get("id")?.isNull != false, "A pair names no single resource: $entry")
                assertEquals(entry.get("actor").get("id").asString(), entry.value("confirmedBy"))
                assertTrue(Instant.parse(entry.value("confirmedAt")) <= Instant.now())
                assertTrue("Ottoline" !in entry.toString() && "Marrable" !in entry.toString(), "No name: $entry")
            }
        }

        @Test
        fun `an erasure writes a delete entry for each row of a pair it removes`() {
            val name = mapOf("firstName" to "Bertil", "lastName" to "Oakenshaw")
            val first = ok(admin.post("/api/v1/people", name))
            repeat(2) { ok(admin.post("/api/v1/people", name + ("confirmDistinct" to true))) }
            val before = pairRemovals().size

            ok(admin.post("/api/v1/people/${first.id()}/erase", etag = first.etag))

            // The first person was in a pair with each of the two others, and a pair has two rows. The pair of the others stays.
            val removals = pairRemovals()
            assertEquals(before + 4, removals.size)
            for (entry in removals) {
                assertTrue(entry.get("resource").get("id")?.isNull != false, "A pair names no single resource: $entry")
                assertTrue(entry.get("changes")?.isEmpty != false, "A delete has no change set: $entry")
                assertTrue("Bertil" !in entry.toString() && "Oakenshaw" !in entry.toString(), "No name: $entry")
            }
        }

        private fun pairRemovals(): List<JsonNode> = entries().filter { it.matches("Parties.PersonDistinctPair", "delete") }

        private fun pairEntries(vararg people: String): List<JsonNode> =
            entries().filter {
                it.matches("Parties.PersonDistinctPair", "create") && it.value("personAId") in people
            }

        private fun JsonNode.value(property: String): String =
            get("changes")
                .values()
                .single { it.get("path").asString() == "/$property" }
                .get("new")
                .asString()

        private class Ids(
            val company: String,
            val address: String,
            val person: String,
            val membership: String,
        )

        private class Created(
            val id: String,
            val etag: String?,
            val addressId: String,
        )

        private fun createAndChangeCompany(): Created {
            var company =
                ok(
                    admin.post(
                        "/api/v1/companies",
                        mapOf(
                            "name" to "Quillfeather Trading",
                            "kind" to "naturalPerson",
                            "registrationNumber" to "REG70000001",
                            "taxNumber" to "TAX70000002",
                            "country" to "CZ",
                            "email" to "quillfeather@example.com",
                            "phone" to "+420700000003",
                            "note" to "Quillnote one",
                        ),
                    ),
                )
            val companyId = company.id()
            val companyUrl = "/api/v1/companies/$companyId"
            company =
                ok(
                    admin.patch(
                        companyUrl,
                        mapOf(
                            "name" to "Ravenbrook Trading",
                            "registrationNumber" to "REG70000004",
                            "taxNumber" to "TAX70000005",
                            "email" to "ravenbrook@example.com",
                            "phone" to "+420700000006",
                            "note" to "Ravennote two",
                        ),
                        company.etag,
                    ),
                )
            company =
                ok(
                    admin.post(
                        "$companyUrl/addresses",
                        mapOf(
                            "type" to "postal",
                            "line1" to "Thistlewood Lane 1",
                            "line2" to "Annex Vellum",
                            "city" to "Marrowford",
                            "postalCode" to "PC70007",
                            "region" to "Glenmoor",
                            "country" to "CZ",
                        ),
                        company.etag,
                    ),
                )
            val addressId = (company.body["addresses"] as List<*>).map { (it as Map<*, *>)["id"] as String }.single()
            company =
                ok(
                    admin.patch(
                        "$companyUrl/addresses/$addressId",
                        mapOf(
                            "line1" to "Bramblegate 2",
                            "line2" to "Wing Cobalt",
                            "city" to "Ashenvale",
                            "postalCode" to "PC70008",
                            "region" to "Fenwick",
                        ),
                        company.etag,
                    ),
                )
            company = ok(admin.call("DELETE", "$companyUrl/addresses/$addressId", etag = company.etag))
            company =
                ok(
                    admin.post(
                        "$companyUrl/addresses",
                        mapOf("type" to "postal", "line1" to "Cinderpath 3", "city" to "Hollowmere", "country" to "CZ"),
                        company.etag,
                    ),
                )

            return Created(companyId, company.etag, addressId)
        }

        private fun createAndChangePeople(): String {
            val person =
                ok(
                    admin.post(
                        "/api/v1/people",
                        mapOf(
                            "firstName" to "Isaveth",
                            "lastName" to "Quillfeather",
                            "title" to "Magistra",
                            "email" to "isaveth@example.com",
                            "phone" to "+420700000009",
                            "note" to "Isanote one",
                        ),
                    ),
                )
            val personId = person.id()
            ok(
                admin.patch(
                    "/api/v1/people/$personId",
                    mapOf(
                        "firstName" to "Orsolya",
                        "lastName" to "Ravenbrook",
                        "title" to "Doctrix",
                        "email" to "orsolya@example.com",
                        "phone" to "+420700000010",
                        "note" to "Orsonote two",
                    ),
                    person.etag,
                ),
            )
            // A namesake, confirmed.
            ok(admin.post("/api/v1/people", mapOf("firstName" to "Orsolya", "lastName" to "Ravenbrook", "confirmDistinct" to true)))
            // Confirmed by the key of the warning instead: the entry of the person says which warning was passed.
            val again = mapOf("firstName" to "Orsolya", "lastName" to "Ravenbrook")
            val refused = admin.post("/api/v1/people", again)
            val key = ((refused.body["errors"] as List<*>).single() as Map<*, *>)["confirm"] as String
            ok(admin.call("POST", "/api/v1/people", again, headers = mapOf("Eolent-Confirm" to key)))
            return personId
        }

        /** Links the person, adds and changes a membership, then erases the company (and with it the person). */
        private fun linkAndErase(
            created: Created,
            personId: String,
        ): String {
            val companyId = created.id
            val companyUrl = "/api/v1/companies/$companyId"
            val company = ok(admin.patch(companyUrl, mapOf("personId" to personId), created.etag))
            val name = ok(admin.post("/api/v1/relationship-names/starting-set")).items.first()["id"]
            val membership =
                ok(
                    admin.post(
                        "/api/v1/memberships",
                        mapOf(
                            "companyId" to companyId,
                            "personId" to personId,
                            "relationshipNameId" to name,
                            "validFrom" to "2026-01-01",
                            "position" to "Deputy of Isaveth",
                        ),
                    ),
                )
            ok(admin.patch("/api/v1/memberships/${membership.id()}", mapOf("position" to "Envoy of Orsolya"), membership.etag))
            ok(admin.post("$companyUrl/erase", etag = company.etag))
            return membership.id()
        }

        // The entries as the unit of work saved them for the log: the data of the audit events in the outbox.
        private fun entries(): List<JsonNode> =
            jdbc
                .queryForList("select json from eolent_outbox where type = 'audit.entry.recorded'", String::class.java)
                .map { mapper.readTree(it!!).get("data") }

        private fun assertNothingLeaks(entries: List<JsonNode>) {
            val log = entries.joinToString("\n") { it.toString() }
            val given =
                listOf(
                    "Quillfeather",
                    "Ravenbrook",
                    "REG70000001",
                    "REG70000004",
                    "TAX70000002",
                    "TAX70000005",
                    "700000003",
                    "700000006",
                    "Quillnote",
                    "Ravennote",
                    "Thistlewood",
                    "Vellum",
                    "Marrowford",
                    "PC70007",
                    "Glenmoor",
                    "Bramblegate",
                    "Cobalt",
                    "Ashenvale",
                    "PC70008",
                    "Fenwick",
                    "Cinderpath",
                    "Hollowmere",
                    "Isaveth",
                    "Orsolya",
                    "Magistra",
                    "Doctrix",
                    "700000009",
                    "700000010",
                    "Isanote",
                    "Orsonote",
                    "Deputy of",
                    "Envoy of",
                )
            assertEquals(emptyList(), given.filter { log.contains(it, ignoreCase = true) }, "The audit log holds values it must not")

            // What is not a personal fact stays readable.
            assertTrue("naturalPerson" in log && "\"CZ\"" in log)
        }

        private fun assertSaysWhatChanged(
            entries: List<JsonNode>,
            ids: Ids,
        ) {
            // The entry still says which property changed.
            fun redacted(
                type: String,
                kind: String,
                id: String,
            ): Set<String> =
                entries
                    .filter { it.matches(type, kind) && it.get("resource").get("id").asString() == id }
                    .flatMap {
                        it
                            .get("changes")
                            ?.values()
                            ?.toList()
                            .orEmpty()
                    }.filter { it.get("redacted")?.asBoolean() == true }
                    .map { it.get("path").asString().removePrefix("/") }
                    .toSet()

            fun assertRedacted(
                type: String,
                kind: String,
                id: String,
                vararg names: String,
            ) {
                val found = redacted(type, kind, id)
                assertTrue(found.containsAll(names.toList()), "$type $kind: $found")
            }
            val companyFacts = arrayOf("name", "registrationNumber", "taxNumber", "email", "phone", "note")
            val addressFacts = arrayOf("line1", "line2", "city", "postalCode", "region")
            val personFacts = arrayOf("firstName", "lastName", "title", "email", "phone", "note")
            assertRedacted("Parties.Company", "create", ids.company, *companyFacts)
            assertRedacted("Parties.Company", "update", ids.company, *companyFacts)
            assertRedacted("Parties.CompanyAddress", "create", ids.address, *addressFacts)
            assertRedacted("Parties.CompanyAddress", "update", ids.address, *addressFacts)
            assertTrue(entries.any { it.matches("Parties.CompanyAddress", "delete") })
            assertRedacted("Parties.Person", "create", ids.person, *personFacts)
            assertRedacted("Parties.Person", "update", ids.person, *personFacts)
            assertRedacted("Parties.Membership", "create", ids.membership, "position")
            assertRedacted("Parties.Membership", "update", ids.membership, "position")
        }

        private fun JsonNode.matches(
            type: String,
            kind: String,
        ) = get("resource").get("type").asString() == type && get("kind").asString() == kind
    }
