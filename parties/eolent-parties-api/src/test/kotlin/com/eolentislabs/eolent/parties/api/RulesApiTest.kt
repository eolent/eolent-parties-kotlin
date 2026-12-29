package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.web.platform.OwnTokenIssuer
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureRestTestClient
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.servlet.client.RestTestClient
import tools.jackson.databind.json.JsonMapper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** Tax numbers (C6), a create with a person (C7), further numbers (C8), an address edit (C9) and erasure (D3, D6) over HTTP. */
@SpringBootTest(classes = [PartiesHost::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class RulesApiTest
    @Autowired
    constructor(
        client: RestTestClient,
        tokens: OwnTokenIssuer,
        private val jdbc: JdbcTemplate,
    ) {
        private val admin = PrincipalCaller(client, Principals.token(tokens, Principals.ADMINISTRATOR))
        private val clerk = PrincipalCaller(client, Principals.token(tokens, Principals.CLERK))
        private var counter = 0

        companion object {
            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PartiesDatabase.register(registry)
        }

        private fun unique() = "${System.nanoTime()}${counter++}"

        private fun ok(answer: Answer): Answer = answer.also { kotlin.test.assertTrue(it.status in 200..299, "${it.status} ${it.body}") }

        private fun body(extra: Map<String, Any?>) = mapOf<String, Any?>("name" to "Firm ${unique()}", "kind" to "legalEntity") + extra

        private fun company(extra: Map<String, Any?> = emptyMap()) = ok(admin.post("/api/v1/companies", body(extra)))

        private fun person() = ok(admin.post("/api/v1/people", mapOf("firstName" to "Jan", "lastName" to "Nowak${unique()}")))

        private fun url(company: Answer) = "/api/v1/companies/${company.id()}"

        @Test
        @Trait("requirement", "C6")
        fun `a tax number is refused with or without its prefix, and the filter lists older duplicates`() {
            val number = unique()
            val first = company(mapOf("taxNumber" to number, "country" to "CZ"))
            val refused = admin.post("/api/v1/companies", body(mapOf("taxNumber" to "CZ$number", "country" to "SK")))
            assertEquals(400, refused.status)
            assertEquals(listOf("Parties.Company.TaxNumberExists"), refused.codes)
            assertEquals(listOf("/taxNumber"), refused.pointers)
            val twin = company(mapOf("taxNumber" to unique(), "country" to "CZ"))
            jdbc.update(
                "update parties_company set tax_key = ?, tax_claim = null where tax_number = ?",
                "CZ$number",
                twin.body["taxNumber"],
            )
            val listed = ok(admin.get("/api/v1/companies?filter[duplicateTaxNumber]=true&includeTotal=true&limit=200"))
            val ids = listed.items.map { it["id"] }
            kotlin.test.assertTrue(first.id() in ids && twin.id() in ids)
            assertEquals(ids.size, (listed.body["totalCount"] as Number).toInt())
            assertEquals(200, admin.get("/api/v1/companies?filter[duplicateTaxNumber]=false").status)
            val invalid = admin.get("/api/v1/companies?filter[duplicateTaxNumber]=yes")
            assertEquals(400, invalid.status)
        }

        @Test
        @Trait("requirement", "C7")
        fun `a company is created with its person, and only by a caller who may read people`() {
            val person = person()
            val linked = body(mapOf("kind" to "naturalPerson", "personId" to person.id()))
            val role = ok(admin.post("/api/v1/roles", mapOf("name" to "Clerk ${unique()}")))
            ok(admin.post("/api/v1/roles/${role.id()}/grants", mapOf("permissions" to listOf("Parties.Companies.Create"))))
            val users = ok(admin.get("/api/v1/users?limit=200")).items
            val user = users.single { it["email"] == "clerk@main.example" }["id"]
            ok(admin.call("PUT", "/api/v1/users/$user/roles/${role.id()}"))
            ok(clerk.post("/api/v1/companies", body(emptyMap())))
            assertEquals(403, clerk.post("/api/v1/companies", linked).status)
            val created = ok(admin.post("/api/v1/companies", linked))
            assertEquals(person.id(), created.body["personId"])
            val again = admin.post("/api/v1/companies", linked)
            assertEquals(listOf("Parties.Company.PersonAlreadyLinked"), again.codes)
            ok(admin.post("/api/v1/people/${person.id()}/erase", etag = person.etag))
            assertEquals(true, ok(admin.get(url(created))).body["isErased"])
        }

        private fun numbers(answer: Answer) = (answer.body["numbers"] as List<*>).map { it as Map<*, *> }

        @Test
        @Trait("requirement", "C8")
        fun `further numbers have their own operations, under the version of the company`() {
            val created = company()
            val value = unique()
            assertEquals(428, admin.post("${url(created)}/numbers", mapOf("type" to "tax", "value" to value, "country" to "DE")).status)
            val added = admin.post("${url(created)}/numbers", mapOf("type" to "tax", "value" to value, "country" to "de"), created.etag)
            assertEquals(201, added.status, "${added.body}")
            val number = numbers(added).single()
            assertEquals("${url(created)}/numbers/${number["id"]}", added.location)
            assertEquals(listOf("tax", value, "DE", null), listOf(number["type"], number["value"], number["country"], number["label"]))
            assertNotEquals(created.etag, added.etag)
            assertEquals(412, admin.patch("${url(created)}/numbers/${number["id"]}", mapOf("value" to "1"), created.etag).status)
            val changed = ok(admin.patch("${url(created)}/numbers/${number["id"]}", mapOf("value" to "${value}1"), added.etag))
            assertEquals("${value}1", numbers(changed).single()["value"])
            val other = company()
            val twin =
                admin.post("${url(other)}/numbers", mapOf("type" to "tax", "value" to "${value}1", "country" to "DE"), other.etag)
            assertEquals(listOf("Parties.Company.NumberExists"), twin.codes)
            assertEquals(listOf("/value"), twin.pointers)
            val removed = ok(admin.call("DELETE", "${url(created)}/numbers/${number["id"]}", etag = changed.etag))
            assertEquals(emptyList(), numbers(removed))
            assertEquals(404, admin.call("DELETE", "${url(created)}/numbers/${number["id"]}", etag = removed.etag).status)
        }

        @Test
        @Trait("requirement", "C9")
        fun `an address is edited in place`() {
            val created = company()
            val added =
                ok(
                    admin.post(
                        "${url(created)}/addresses",
                        mapOf("type" to "postal", "line1" to "Main 1", "city" to "Praha", "country" to "CZ"),
                        created.etag,
                    ),
                )
            val id = (added.body["addresses"] as List<*>).map { (it as Map<*, *>)["id"] }.single()
            val changed = ok(admin.patch("${url(created)}/addresses/$id", mapOf("city" to "Brno"), added.etag))
            val address = (changed.body["addresses"] as List<*>).map { it as Map<*, *> }.single()
            assertEquals(listOf(id, "Main 1", "Brno"), listOf(address["id"], address["line1"], address["city"]))
            assertNotEquals(added.etag, changed.etag)
        }

        private fun audit(entityId: Any?): List<String> {
            val mapper = JsonMapper.builder().build()
            return jdbc
                .queryForList("select json from eolent_outbox where type = 'audit.entry.recorded'", String::class.java)
                .map { mapper.readTree(it!!).get("data") }
                .filter { it.get("resource")?.get("id")?.asString() == entityId }
                .map { it.toString() }
        }

        @Test
        @Trait("requirement", "D3")
        @Trait("requirement", "D6")
        fun `erasure logs what it removes without the values, and clears the position of a membership`() {
            val person = person()
            val created = company(mapOf("kind" to "naturalPerson", "personId" to person.id()))
            val withAddress =
                ok(
                    admin.post(
                        "${url(created)}/addresses",
                        mapOf("type" to "postal", "line1" to "Thistlewood 1", "city" to "Marrowford", "country" to "CZ"),
                        created.etag,
                    ),
                )
            val value = unique()
            val withNumber =
                ok(
                    admin.post(
                        "${url(created)}/numbers",
                        mapOf("type" to "other", "value" to value, "country" to "CZ", "label" to "Quillbadge"),
                        withAddress.etag,
                    ),
                )
            ok(admin.post("/api/v1/relationship-names/starting-set"))
            val names = ok(admin.get("/api/v1/relationship-names?limit=50")).items
            val membership =
                ok(
                    admin.post(
                        "/api/v1/memberships",
                        mapOf(
                            "companyId" to company().id(),
                            "personId" to person.id(),
                            "relationshipNameId" to names.first()["id"],
                            "validFrom" to "2026-01-01",
                            "position" to "Ravenkeeper",
                        ),
                    ),
                )
            val addressId = (withNumber.body["addresses"] as List<*>).map { (it as Map<*, *>)["id"] }.single()
            val numberId = numbers(withNumber).single()["id"]
            ok(admin.post("${url(created)}/erase", etag = withNumber.etag))
            val read = ok(admin.get("/api/v1/memberships/${membership.id()}"))
            assertNull(read.body["position"])
            assertNotEquals(membership.etag, read.etag)
            for (id in listOf(addressId, numberId)) {
                kotlin.test.assertTrue(audit(id).any { "\"kind\":\"delete\"" in it.lowercase() }, "${audit(id)}")
            }
            val log = (audit(addressId) + audit(numberId) + audit(membership.id())).joinToString()
            for (secret in listOf("Thistlewood", "Marrowford", value, "Quillbadge", "Ravenkeeper")) {
                kotlin.test.assertFalse(secret in log, secret)
            }
        }
    }
