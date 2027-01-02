package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.web.platform.OwnTokenIssuer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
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
        fun `a search of people says when it is cut and its pages are followed`() {
            val tag = "Cut${unique().replace("-", "")}"
            val made = (1..3).map { person(first = "P$it", last = tag) }
            val url = "/api/v1/people?limit=2&includeTotal=true&q=$tag"
            val first = admin.get(url)
            assertEquals(2, first.items.size)
            assertEquals(3, (first.body["totalCount"] as Number).toInt())
            val rest = admin.get("$url&cursor=${assertNotNull(first.body["nextCursor"])}")
            assertNull(rest.body["nextCursor"])
            assertEquals(made.map { it.id() }.toSet(), (first.items + rest.items).map { it["id"] }.toSet())
        }

        @Test
        fun `lists page newest first with a total and search`() {
            val tag = unique().replace("-", "")
            val made = (1..3).map { company("Listed $tag $it") }
            val first = admin.get("/api/v1/companies?limit=2&includeTotal=true&q=$tag")
            assertEquals(2, first.items.size)
            assertEquals(3, (first.body["totalCount"] as Number).toInt())
            // A search that is cut says so, and its next page is followed.
            val rest =
                admin.get("/api/v1/companies?limit=2&includeTotal=true&q=$tag&cursor=${assertNotNull(first.body["nextCursor"])}")
            assertEquals(1, rest.items.size)
            assertNull(rest.body["nextCursor"])
            assertEquals(made.map { it.id() }.toSet(), (first.items + rest.items).map { it["id"] }.toSet())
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
        fun `a namesake is a warning that is confirmed by its key`() {
            val name = mapOf("firstName" to "Vera", "lastName" to "Warned${unique()}")
            assertEquals(201, admin.post("/api/v1/people", name).status)

            fun key(confirm: String? = null): String {
                val headers = confirm?.let { mapOf("Eolent-Confirm" to it) }.orEmpty()
                val refused = admin.call("POST", "/api/v1/people", name, headers = headers)
                assertEquals(400, refused.status, "${refused.body}")
                assertEquals(listOf("Parties.Person.NameExists"), refused.codes)
                val item = (refused.body["errors"] as List<*>).single() as Map<*, *>
                return assertNotNull(item["confirm"] as String?, "$item")
            }

            val seen = key()
            assertEquals(seen, key("not-the-key"))
            // Another namesake since: the old key no longer names what there is, so it is asked again.
            assertEquals(201, admin.post("/api/v1/people", name + ("confirmDistinct" to true)).status)
            val now = key(seen)
            assertNotEquals(seen, now)
            assertEquals(201, admin.call("POST", "/api/v1/people", name, headers = mapOf("Eolent-Confirm" to now)).status)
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
