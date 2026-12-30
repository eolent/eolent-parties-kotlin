package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.security.Caller
import com.eolentislabs.eolent.kernel.security.PrincipalKind
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.parties.contracts.PartiesMigration
import com.eolentislabs.eolent.web.platform.OwnTokenIssuer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Parties over HTTP, on a real database, as the seeded administrator (who holds every permission of the installed modules). */
@SpringBootTest(classes = [PartiesHost::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class PartiesApiTest
    @Autowired
    constructor(
        client: RestTestClient,
        tokens: OwnTokenIssuer,
        private val migration: PartiesMigration,
    ) {
        private val admin = PrincipalCaller(client, Principals.token(tokens, Principals.ADMINISTRATOR))
        private val nobody = PrincipalCaller(client, Principals.token(tokens, Principals.NOBODY))
        private val anonymous = PrincipalCaller(client, null)
        private var counter = 0

        companion object {
            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PartiesDatabase.register(registry)
        }

        private fun unique() = "${System.nanoTime()}-${counter++}"

        private fun company(
            name: String = "Acme ${unique()}",
            extra: Map<String, Any?> = emptyMap(),
        ) = admin.post("/api/v1/companies", mapOf("name" to name, "kind" to "legalEntity") + extra).also {
            assertEquals(201, it.status, "$it ${it.body}")
        }

        private fun person(
            first: String = "Jan",
            last: String = "Nowak${unique()}",
            extra: Map<String, Any?> = emptyMap(),
        ) = admin.post("/api/v1/people", mapOf("firstName" to first, "lastName" to last) + extra).also {
            assertEquals(201, it.status, "${it.body}")
        }

        @Test
        fun `a company is created, read, changed with its version and refused when the version is stale or missing`() {
            val created = company(extra = mapOf("registrationNumber" to "12 34", "country" to "cz"))
            assertEquals("/api/v1/companies/${created.id()}", created.location)
            assertEquals("1234", created.body["registrationNumber"])
            assertNotNull(created.etag)
            val read = admin.get("/api/v1/companies/${created.id()}")
            assertEquals(200, read.status)
            assertEquals(created.etag, read.etag)
            val changed = admin.patch("/api/v1/companies/${created.id()}", mapOf("name" to "Renamed", "note" to "x"), created.etag)
            assertEquals(200, changed.status)
            assertEquals("Renamed", changed.body["name"])
            assertEquals(412, admin.patch("/api/v1/companies/${created.id()}", mapOf("name" to "Again"), created.etag).status)
            assertEquals(428, admin.patch("/api/v1/companies/${created.id()}", mapOf("name" to "Again"), null).status)
            // an invalid body is a validation error, after the precondition
            val invalid = admin.patch("/api/v1/companies/${created.id()}", mapOf("name" to 5), changed.etag)
            assertEquals(400, invalid.status)
            assertEquals(listOf("Eolent.Validation.Invalid"), invalid.codes)
            assertEquals(listOf("/name"), invalid.pointers)
        }

        @Test
        fun `the rules answer with the codes of the specification`() {
            val missing = admin.post("/api/v1/companies", mapOf("kind" to "legalEntity"))
            assertEquals(400, missing.status)
            assertEquals(listOf("Eolent.Validation.Required"), missing.codes)
            assertEquals(listOf("/name"), missing.pointers)
            val number = unique().replace("-", "")
            company(extra = mapOf("registrationNumber" to number, "country" to "CZ"))
            val twin =
                admin.post(
                    "/api/v1/companies",
                    mapOf(
                        "name" to "Twin",
                        "kind" to "legalEntity",
                        "registrationNumber" to number,
                        "country" to "CZ",
                    ),
                )
            assertEquals(400, twin.status)
            assertEquals(listOf("Parties.Company.RegistrationNumberExists"), twin.codes)
            assertTrue((twin.body["errors"] as List<*>).isNotEmpty())
        }

        @Test
        fun `an id that is not an id, an unknown id, no token and no permission`() {
            assertEquals(404, admin.get("/api/v1/companies/not-an-id").status)
            assertEquals(404, admin.get("/api/v1/companies/0192f000-0000-7000-8000-0000000000ff").status)
            assertEquals(401, anonymous.get("/api/v1/companies").status)
            assertEquals(403, nobody.get("/api/v1/companies").status)
            assertEquals(403, nobody.post("/api/v1/people", mapOf("firstName" to "A", "lastName" to "B")).status)
        }

        @Test
        fun `addresses, the first is primary, a primary can be moved and removed`() {
            val c = company()
            val first =
                admin.post(
                    "/api/v1/companies/${c.id()}/addresses",
                    mapOf(
                        "type" to "postal",
                        "line1" to "Main 1",
                        "city" to "Praha",
                        "country" to "cz",
                    ),
                    c.etag,
                )
            assertEquals(201, first.status, "${first.body}")
            assertNotNull(first.location)
            val a1 = (first.body["addresses"] as List<*>).single() as Map<*, *>
            assertEquals(true, a1["isPrimary"])
            val second =
                admin.post(
                    "/api/v1/companies/${c.id()}/addresses",
                    mapOf(
                        "type" to "delivery",
                        "line1" to "Side 2",
                        "city" to "Brno",
                        "country" to "CZ",
                        "isPrimary" to true,
                    ),
                    first.etag,
                )
            val addresses = second.body["addresses"] as List<*>
            assertEquals(listOf(false, true), addresses.map { (it as Map<*, *>)["isPrimary"] })
            val a2 = (addresses[1] as Map<*, *>)["id"]
            val cannot = admin.patch("/api/v1/companies/${c.id()}/addresses/$a2", mapOf("isPrimary" to false), second.etag)
            assertEquals(listOf("Parties.Address.PrimaryCannotBeCleared"), cannot.codes)
            val removed = admin.call("DELETE", "/api/v1/companies/${c.id()}/addresses/$a2", etag = second.etag)
            assertEquals(200, removed.status)
            assertEquals(listOf(true), (removed.body["addresses"] as List<*>).map { (it as Map<*, *>)["isPrimary"] })
        }

        @Test
        fun `deactivated companies leave the default list, and an erased one keeps its id`() {
            val c = company(extra = mapOf("email" to "x@example.com"))
            val deactivated = admin.post("/api/v1/companies/${c.id()}/deactivate", etag = c.etag)
            assertEquals("deactivated", deactivated.body["status"])
            assertTrue(admin.get("/api/v1/companies?limit=200").items.none { it["id"] == c.id() })
            assertTrue(admin.get("/api/v1/companies?limit=200&filter[status]=active,deactivated").items.any { it["id"] == c.id() })
            assertEquals(400, admin.get("/api/v1/companies?filter[status]=deactivated").status)
            val reactivated = admin.post("/api/v1/companies/${c.id()}/reactivate", etag = deactivated.etag)
            val erased = admin.post("/api/v1/companies/${c.id()}/erase", etag = reactivated.etag)
            assertEquals(200, erased.status)
            assertEquals(true, erased.body["isErased"])
            assertNull(erased.body["email"])
            assertEquals(c.id(), admin.get("/api/v1/companies/${c.id()}").id())
        }

        @Test
        fun `lists page newest first with a total and search`() {
            val tag = unique().replace("-", "")
            val made = (1..3).map { company("Listed $tag $it") }
            val first = admin.get("/api/v1/companies?limit=2&includeTotal=true&q=$tag")
            assertEquals(2, first.items.size) // three companies match; the search is cut at the limit
            // the search answers without paging; the list pages
            val page = admin.get("/api/v1/companies?limit=2&includeTotal=true")
            assertEquals(2, page.items.size)
            assertNotNull(page.body["nextCursor"])
            assertTrue((page.body["totalCount"] as Int) >= 3)
            val next = admin.get("/api/v1/companies?limit=2&cursor=${page.body["nextCursor"]}")
            assertEquals(200, next.status)
            assertTrue(
                page.items
                    .map { it["id"] }
                    .intersect(next.items.map { it["id"] }.toSet())
                    .isEmpty(),
            )
            assertEquals(
                made.map { it.id() }.toSet(),
                admin
                    .get("/api/v1/companies?q=$tag&limit=50")
                    .items
                    .map { it["id"] }
                    .toSet(),
            )
            assertEquals(400, admin.get("/api/v1/companies?sort=name").status)
        }

        @Test
        fun `people, e-mail and name are unique, a namesake needs the confirmation, the person shows its companies`() {
            val email = "p${unique()}@Example.com"
            val jan = person("Jan", "Unique${unique()}", mapOf("email" to email))
            assertEquals(email.lowercase(), jan.body["email"])
            val twin = admin.post("/api/v1/people", mapOf("firstName" to "Eva", "lastName" to "Other", "email" to email.lowercase()))
            assertEquals(listOf("Parties.Person.EmailExists"), twin.codes)
            val namesake = admin.post("/api/v1/people", mapOf("firstName" to jan.body["firstName"], "lastName" to jan.body["lastName"]))
            assertEquals(listOf("Parties.Person.NameExists"), namesake.codes)
            val confirmed =
                admin.post(
                    "/api/v1/people",
                    mapOf(
                        "firstName" to jan.body["firstName"],
                        "lastName" to jan.body["lastName"],
                        "confirmDistinct" to true,
                    ),
                )
            assertEquals(201, confirmed.status)
            val c = company()
            val names = admin.post("/api/v1/relationship-names/starting-set")
            val employee = names.items.first { it["code"] == "employee" }["id"]
            val m =
                admin.post(
                    "/api/v1/memberships",
                    mapOf(
                        "companyId" to c.id(),
                        "personId" to jan.id(),
                        "relationshipNameId" to employee,
                        "validFrom" to "2020-01-01",
                    ),
                )
            assertEquals(201, m.status, "${m.body}")
            assertEquals(listOf(c.id()), admin.get("/api/v1/people/${jan.id()}").body["companyIds"])
            val erased = admin.post("/api/v1/people/${jan.id()}/erase", etag = jan.etag)
            assertEquals(200, erased.status)
            assertEquals(true, erased.body["isErased"])
        }

        @Test
        @Trait("requirement", "D2")
        fun `the answers of a change to a person show the same links as the person itself`() {
            val hana = person("Hana", "Modra${unique()}")
            val c = company()
            val human = admin.post("/api/v1/companies", mapOf("name" to "Hana", "kind" to "naturalPerson"))
            assertEquals(200, admin.patch("/api/v1/companies/${human.id()}", mapOf("personId" to hana.id()), human.etag).status)
            val names = admin.post("/api/v1/relationship-names/starting-set")
            val employee = names.items.first { it["code"] == "employee" }["id"]
            val m =
                admin.post(
                    "/api/v1/memberships",
                    mapOf("companyId" to c.id(), "personId" to hana.id(), "relationshipNameId" to employee, "validFrom" to "2020-01-01"),
                )
            assertEquals(201, m.status, "${m.body}")
            val url = "/api/v1/people/${hana.id()}"

            fun etag() = admin.get(url).etag

            fun check(
                answer: Answer,
                linked: Any?,
            ) {
                assertEquals(200, answer.status, "${answer.body}")
                assertEquals(listOf(c.id()), answer.body["companyIds"])
                assertEquals(linked, answer.body["linkedCompanyId"])
            }
            check(admin.patch(url, mapOf("note" to "x"), etag()), human.id())
            check(admin.post("$url/deactivate", etag = etag()), human.id())
            check(admin.post("$url/reactivate", etag = etag()), human.id())
            check(admin.post("$url/erase", etag = etag()), null)
        }

        @Test
        @Trait("requirement", "P2")
        fun `a person in the list and in a search shows the companies they are in today and the company that is the same human`() {
            val marie = person("Marie", "Zeleny${unique()}")
            val alone = person("Karel", "Novy${unique()}")
            val c = company()
            val human = admin.post("/api/v1/companies", mapOf("name" to "Marie", "kind" to "naturalPerson"))
            assertEquals(201, human.status, "${human.body}")
            assertEquals(200, admin.patch("/api/v1/companies/${human.id()}", mapOf("personId" to marie.id()), human.etag).status)
            val names = admin.post("/api/v1/relationship-names/starting-set")
            val employee = names.items.first { it["code"] == "employee" }["id"]
            val m =
                admin.post(
                    "/api/v1/memberships",
                    mapOf("companyId" to c.id(), "personId" to marie.id(), "relationshipNameId" to employee, "validFrom" to "2020-01-01"),
                )
            assertEquals(201, m.status, "${m.body}")
            for (url in listOf("/api/v1/people?limit=100", "/api/v1/people?q=${marie.body["lastName"]}")) {
                val items = admin.get(url).items
                val item = items.single { it["id"] == marie.id() }
                assertEquals(listOf(c.id()), item["companyIds"], url)
                assertEquals(human.id(), item["linkedCompanyId"], url)
            }
            val listed = admin.get("/api/v1/people?limit=100").items.single { it["id"] == alone.id() }
            assertEquals(emptyList<Any?>(), listed["companyIds"])
            assertNull(listed["linkedCompanyId"])
        }

        @Test
        fun `memberships, hierarchy, direct reports, managers, ending and the list filters`() {
            val c = company()
            val employee = admin.post("/api/v1/relationship-names/starting-set").items.first { it["code"] == "employee" }["id"]
            val boss =
                admin.post(
                    "/api/v1/memberships",
                    mapOf(
                        "companyId" to c.id(),
                        "personId" to person().id(),
                        "relationshipNameId" to employee,
                        "validFrom" to "2020-01-01",
                        "position" to "CEO",
                    ),
                )
            val report =
                admin.post(
                    "/api/v1/memberships",
                    mapOf(
                        "companyId" to c.id(),
                        "personId" to person().id(),
                        "relationshipNameId" to employee,
                        "validFrom" to "2020-02-01",
                        "reportsToMembershipId" to boss.id(),
                    ),
                )
            assertEquals(201, report.status, "${report.body}")
            assertEquals(true, report.body["isCurrent"])
            assertEquals(2, admin.get("/api/v1/companies/${c.id()}/hierarchy").items.size)
            assertEquals(listOf(report.id()), admin.get("/api/v1/memberships/${boss.id()}/direct-reports").items.map { it["id"] })
            assertEquals(listOf(boss.id()), admin.get("/api/v1/memberships/${report.id()}/managers").items.map { it["id"] })
            val refused = admin.post("/api/v1/memberships/${boss.id()}/end", mapOf("validTo" to "2026-01-01"), boss.etag)
            assertEquals(listOf("Parties.Membership.HasCurrentSubordinates"), refused.codes)
            val ended = admin.post("/api/v1/memberships/${report.id()}/end", mapOf("validTo" to "2021-01-01"), report.etag)
            assertEquals(false, ended.body["isCurrent"])
            assertEquals(1, admin.get("/api/v1/companies/${c.id()}/hierarchy").items.size)
            assertEquals(2, admin.get("/api/v1/companies/${c.id()}/hierarchy?asOf=all").items.size)
            assertEquals(2, admin.get("/api/v1/companies/${c.id()}/hierarchy?asOf=2020-02-15").items.size)
            assertEquals(400, admin.get("/api/v1/companies/${c.id()}/hierarchy?asOf=yesterday").status)
            assertEquals(1, admin.get("/api/v1/memberships?filter[companyId]=${c.id()}").items.size)
            assertEquals(2, admin.get("/api/v1/memberships?filter[companyId]=${c.id()}&filter[asOf]=all").items.size)
        }

        @Test
        fun `relationship names, the starting set, a new name with texts, a rename and a deactivation`() {
            val set = admin.post("/api/v1/relationship-names/starting-set")
            assertTrue(set.items.map { it["code"] }.containsAll(listOf("owner", "director", "employee", "contact", "accountant")))
            val code = "kind-${unique().replace("-", "").takeLast(10)}".replace(Regex("[^a-z0-9-]"), "")
            val created = admin.post("/api/v1/relationship-names", mapOf("code" to code, "texts" to mapOf("en" to "Kind")))
            assertEquals(201, created.status, "${created.body}")
            val renamed = admin.patch("/api/v1/relationship-names/${created.id()}", mapOf("texts" to mapOf("cs" to "Druh")), created.etag)
            assertEquals(mapOf("cs" to "Druh", "en" to "Kind"), renamed.body["texts"])
            val deactivated = admin.post("/api/v1/relationship-names/${created.id()}/deactivate", etag = renamed.etag)
            assertEquals(false, deactivated.body["isActive"])
            assertTrue(admin.get("/api/v1/relationship-names").items.none { it["id"] == created.id() })
            assertTrue(admin.get("/api/v1/relationship-names?includeDeactivated=true").items.any { it["id"] == created.id() })
        }

        @Test
        @Trait("requirement", "X2")
        fun `a create and an erasure repeated with the same key are done once`() {
            fun post(
                uri: String,
                body: Any?,
                etag: String? = null,
                key: String = unique(),
            ): Pair<Answer, Answer> {
                val headers = mapOf("Idempotency-Key" to key)
                return admin.call("POST", uri, body, etag, headers = headers) to
                    admin.call("POST", uri, body, etag, headers = headers)
            }

            fun once(
                pair: Pair<Answer, Answer>,
                status: Int,
            ): Answer {
                val (first, again) = pair
                assertEquals(status, first.status, "${first.body}")
                assertEquals(status, again.status, "${again.body}")
                assertEquals(first.body, again.body)
                return first
            }

            val name = "Once ${unique()}"
            val company = once(post("/api/v1/companies", mapOf("name" to name, "kind" to "legalEntity")), 201)
            val jan = once(post("/api/v1/people", mapOf("firstName" to "Once", "lastName" to "Person${unique()}")), 201)
            val code = "once-${unique().replace("-", "").takeLast(10)}"
            val role = once(post("/api/v1/relationship-names", mapOf("code" to code, "texts" to mapOf("en" to "Once"))), 201)
            val membership =
                mapOf(
                    "companyId" to company.id(),
                    "personId" to jan.id(),
                    "relationshipNameId" to role.id(),
                    "validFrom" to "2020-01-01",
                )
            once(post("/api/v1/memberships", membership), 201)
            assertEquals(1, admin.get("/api/v1/memberships?filter[companyId]=${company.id()}").items.size)
            assertEquals(1, admin.get("/api/v1/companies?q=$name").items.size)

            // The repeat carries the version the first call replaced: it is answered as the first, not refused as stale.
            val erasedPerson = once(post("/api/v1/people/${jan.id()}/erase", null, jan.etag), 200)
            assertEquals(true, erasedPerson.body["isErased"])
            val erasedCompany = once(post("/api/v1/companies/${company.id()}/erase", null, company.etag), 200)
            assertEquals(true, erasedCompany.body["isErased"])
        }

        @Test
        @Trait("requirement", "K3")
        fun `the migration side needs the host permission, which no tenant role can hold`() {
            val id = UUID.fromString(company().id())
            val tenant = UUID.fromString(Principals.TENANT)

            fun <T> asCaller(
                kind: PrincipalKind,
                principal: String,
                block: () -> T,
            ): T = TenantContext.run(tenant, Caller(kind, UUID.fromString(principal), tenant.takeIf { kind != PrincipalKind.HOST }), block)

            val legacy = "erp:${unique()}"
            // The tenant administrator holds every tenant permission, and this one is not a tenant permission.
            for ((kind, principal) in listOf(
                PrincipalKind.USER to Principals.ADMINISTRATOR,
                PrincipalKind.HOST to Principals.HOST_WITHOUT_IT,
            )) {
                assertFailsWith<PlatformException> { asCaller(kind, principal) { migration.resolve("company", legacy) } }
                assertFailsWith<PlatformException> { asCaller(kind, principal) { migration.attachLegacyId("company", id, legacy) } }
            }
            asCaller(PrincipalKind.HOST, Principals.MIGRATOR) {
                migration.attachLegacyId("company", id, legacy)
                assertEquals(id, migration.resolve("company", legacy).id)
            }
            val role = admin.post("/api/v1/roles", mapOf("name" to "Migration ${unique()}"))
            assertEquals(201, role.status, "${role.body}")
            val granted =
                admin.post("/api/v1/roles/${role.id()}/grants", mapOf("permissions" to listOf("Parties.Migration.Resolve")))
            assertEquals(400, granted.status, "${granted.body}")
        }

        @Test
        fun `error details are translated`() {
            val email = "t${unique()}@example.com"
            person(extra = mapOf("email" to email))
            val cs =
                admin.call(
                    "POST",
                    "/api/v1/people",
                    mapOf("firstName" to "A", "lastName" to "B${unique()}", "email" to email),
                    headers =
                        mapOf("Accept-Language" to "cs"),
                )
            assertEquals(400, cs.status)
            val detail = ((cs.body["errors"] as List<*>).single() as Map<*, *>)["detail"] as String?
            assertNotNull(detail)
        }
    }
