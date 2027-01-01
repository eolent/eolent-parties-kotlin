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
import java.util.UUID
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The import of companies and people (hub spec/import.md, PRD IM1) and the address of a create (C2), over HTTP. */
@SpringBootTest(classes = [PartiesHost::class], webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureRestTestClient
class ImportApiTest
    @Autowired
    constructor(
        client: RestTestClient,
        tokens: OwnTokenIssuer,
        dataSource: DataSource,
    ) {
        private val admin = PrincipalCaller(client, Principals.token(tokens, Principals.ADMINISTRATOR))
        private val companyImporter = PrincipalCaller(client, Principals.token(tokens, Principals.COMPANY_IMPORTER))
        private val peopleImporter = PrincipalCaller(client, Principals.token(tokens, Principals.PEOPLE_IMPORTER))
        private val clerk = PrincipalCaller(client, Principals.token(tokens, Principals.CLERK))
        private val nobody = PrincipalCaller(client, Principals.token(tokens, Principals.NOBODY))
        private val jdbc = JdbcTemplate(dataSource)
        private val mapper = JsonMapper.builder().build()

        // Unique values of this test, so that the other tests on the same database are not seen. Only letters in names.
        private val run =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(12)
        private val letters = run.map { 'a' + Character.digit(it, 16) }.joinToString("")

        companion object {
            private const val COMPANIES = "/api/v1/companies/actions/import"
            private const val PEOPLE = "/api/v1/people/actions/import"

            @JvmStatic
            @DynamicPropertySource
            fun database(registry: DynamicPropertyRegistry) = PartiesDatabase.register(registry)
        }

        private fun ok(answer: Answer): Answer = answer.also { assertTrue(it.status in 200..299, "${it.status} ${it.body}") }

        private fun import(
            caller: PrincipalCaller,
            path: String,
            dryRun: Boolean,
            vararg rows: Map<String, Any?>,
        ): Answer = ok(caller.post(path, mapOf("dryRun" to dryRun, "rows" to rows.toList())))

        private fun Answer.number(name: String): Int = (body[name] as Number).toInt()

        private fun Answer.errors(): List<Triple<Int, String?, String>> =
            (body["errors"] as List<*>).map { it as Map<*, *> }.map {
                Triple((it["row"] as Number).toInt(), it["field"] as String?, it["code"] as String)
            }

        private fun Answer.details(): List<String?> = (body["errors"] as List<*>).map { (it as Map<*, *>)["detail"] as String? }

        private fun company(
            name: String,
            vararg values: Pair<String, Any?>,
        ): Map<String, Any?> = mapOf("name" to "$name $run", "kind" to "legalEntity", *values)

        // The ids as the API gives them: how the database stores one differs between the two.
        private fun companyIds(): List<String> = ok(admin.get("/api/v1/companies?q=$run&limit=50")).items.map { it["id"] as String }

        private fun companies(): Int =
            jdbc.queryForObject("select count(*) from parties_company where name like ?", Int::class.java, "%$run%")!!

        private fun addresses(): Int =
            jdbc.queryForObject(
                "select count(*) from parties_company_address a where exists " +
                    "(select 1 from parties_company c where c.id = a.company_id and c.name like ?)",
                Int::class.java,
                "%$run%",
            )!!

        private fun outbox(type: String): List<JsonNode> =
            jdbc
                .queryForList("select json from eolent_outbox where type = ?", String::class.java, type)
                .map { mapper.readTree(it!!).get("data") }

        private fun imports(entity: String): Int =
            outbox("audit.entry.recorded").count {
                it.get("action")?.asString() == "import" && it.get("resource").get("type").asString() == "Parties.$entity"
            }

        // A role with these permissions for the seeded user with this e-mail address.
        private fun grant(
            email: String,
            vararg permissions: String,
        ) {
            val role = ok(admin.post("/api/v1/roles", mapOf("name" to "Import ${UUID.randomUUID()}")))
            ok(admin.post("/api/v1/roles/${role.id()}/grants", mapOf("permissions" to permissions.toList())))
            val user = ok(admin.get("/api/v1/users?limit=200")).items.single { it["email"] == email }["id"]
            ok(admin.call("PUT", "/api/v1/users/$user/roles/${role.id()}"))
        }

        private fun grantCompanyImporter() = grant("company-importer@main.example", "Parties.Companies.Create", "Parties.Companies.Import")

        private fun grantPeopleImporter() = grant("people-importer@main.example", "Parties.People.Create", "Parties.People.Import")

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "C1")
        @Trait("requirement", "C3")
        fun `a check of companies writes nothing, and the import creates them with their entries and one of the import`() {
            val number = "${System.nanoTime()}"
            val spaced = number.chunked(3).joinToString(" ")
            val rows =
                arrayOf(
                    company("Acme", "registrationNumber" to spaced, "taxNumber" to "CZ$number", "country" to "cz"),
                    company("Bare"),
                )
            val before = imports("Company")

            val check = import(admin, COMPANIES, true, *rows)
            assertEquals(Triple(2, 0, 0), Triple(check.number("wouldCreate"), check.number("skipped"), check.errors().size))
            assertEquals(0, companies())
            assertEquals(before, imports("Company"))

            val created = import(admin, COMPANIES, false, *rows)
            assertEquals(2 to 0, created.number("created") to created.number("skipped"))
            assertEquals(2, companies())
            val ids = companyIds().toSet()
            assertEquals(2, ids.size)
            assertEquals(2, outbox("audit.entry.recorded").count { it.get("resource").get("id")?.asString() in ids })
            assertEquals(before + 1, imports("Company"))

            // The same rows again: the one with a registration number is there; the other has no key and is created again.
            val again = import(admin, COMPANIES, false, *rows)
            assertEquals(1 to 1, again.number("created") to again.number("skipped"))
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "C3")
        @Trait("requirement", "C6")
        fun `a tax number is taken once with or without its prefix, also between two rows of one request`() {
            val stored = "${System.nanoTime()}"
            val twice = "${System.nanoTime() + 1}"
            val key = "${System.nanoTime() + 2}"
            val first = company("First", "taxNumber" to "CZ$stored", "country" to "CZ")
            import(admin, COMPANIES, false, first)
            val id = companyIds().single()

            for (dryRun in listOf(true, false)) {
                val answer =
                    import(
                        admin,
                        COMPANIES,
                        dryRun,
                        company("Stored clash", "taxNumber" to stored, "country" to "CZ"),
                        company("One", "taxNumber" to twice, "country" to "CZ"),
                        company("Two", "taxNumber" to "CZ$twice", "country" to "CZ"),
                        company("Same key", "registrationNumber" to key, "country" to "CZ"),
                        company("Same key too", "registrationNumber" to key.chunked(2).joinToString(" "), "country" to "cz"),
                    )
                assertEquals(
                    listOf(
                        Triple(1, "taxNumber", "Parties.Company.TaxNumberExists"),
                        Triple(3, "taxNumber", "Parties.Company.TaxNumberExists"),
                        Triple(4, "registrationNumber", "Eolent.Validation.Duplicate"),
                        Triple(5, "registrationNumber", "Eolent.Validation.Duplicate"),
                    ),
                    answer.errors(),
                )
                // The refusal names the company that holds the number (C6).
                assertTrue(id in answer.details().first()!!, "$id: ${answer.details()}")
                assertEquals(1, companies())
            }
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "C7")
        fun `a row names the person of a company by e-mail, and linking needs the permission to read people`() {
            grantCompanyImporter()
            val email = "eva.$run@example.com"
            val person = ok(admin.post("/api/v1/people", mapOf("firstName" to "Eva", "lastName" to "Sample$letters", "email" to email)))
            val row = company("Eva", "kind" to "naturalPerson", "person" to " ${email.uppercase()} ")
            val unknown = company("Nobody", "kind" to "naturalPerson", "person" to "nobody.$run@example.com")

            // Without Parties.People.Read nobody is matched, known or not, and an id is refused as in a create.
            val hidden = import(companyImporter, COMPANIES, false, row, unknown)
            assertEquals(
                listOf(1, 2).map { Triple(it, "person", "Eolent.Validation.UnknownValue") },
                hidden.errors(),
            )
            val byId = import(companyImporter, COMPANIES, false, company("Eva", "kind" to "naturalPerson", "personId" to person.id()))
            assertEquals(listOf(Triple(1, null as String?, "Eolent.Forbidden")), byId.errors())

            assertEquals(1, import(admin, COMPANIES, false, row).number("created"))
            val twice = import(admin, COMPANIES, false, company("Another", "kind" to "naturalPerson", "person" to email))
            assertEquals(listOf(Triple(1, "person", "Parties.Company.PersonAlreadyLinked")), twice.errors())
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "P1")
        @Trait("requirement", "P3")
        fun `people are skipped by e-mail, and a namesake needs the confirmation that a create needs`() {
            grantPeopleImporter()
            val jan = mapOf("firstName" to "Jan", "lastName" to "Sample$letters", "email" to "jan.$run@example.com")
            val petra = mapOf("firstName" to "Petra", "lastName" to "Example$letters")

            assertEquals(2, import(peopleImporter, PEOPLE, true, jan, petra).number("wouldCreate"))
            assertEquals(2, import(peopleImporter, PEOPLE, false, jan, petra).number("created"))

            // The row with an e-mail is there; the one without has no key and its name is taken.
            val again = import(peopleImporter, PEOPLE, false, jan, petra)
            assertEquals(0 to 1, again.number("created") to again.number("skipped"))
            assertEquals(listOf(Triple(2, "lastName", "Parties.Person.NameExists")), again.errors())

            val confirmation = petra + ("confirmDistinct" to true)
            assertEquals(1, import(peopleImporter, PEOPLE, false, confirmation).errors().size)
            assertEquals(1, import(admin, PEOPLE, false, confirmation).number("created"))
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "P1")
        fun `a refused row repeats nothing of the person`() {
            val secret = "Zdislava$letters"
            ok(admin.post("/api/v1/people", mapOf("firstName" to secret, "lastName" to secret, "email" to "$secret@example.com")))

            val answer =
                import(
                    admin,
                    PEOPLE,
                    false,
                    mapOf("firstName" to secret, "lastName" to secret, "phone" to "+420 999 888 777"),
                    mapOf("firstName" to "Twin", "lastName" to "Once$letters", "email" to "twin.$run@example.com"),
                    mapOf("firstName" to "Twinned", "lastName" to "Once$letters", "email" to "TWIN.$run@example.com"),
                    mapOf("firstName" to "Quido", "lastName" to "Wrongmail", "email" to "quido.example.com", "note" to 5),
                    mapOf("firstName" to "Quirin", "lastName" to "Wrongaddress", "email" to "quirin.example.com"),
                )

            assertEquals(5, answer.errors().size, "${answer.errors()}")
            val text = answer.body.toString()
            for (value in listOf(secret, "999", "twin.", "Once$letters", "Quido", "quido", "Quirin", "quirin")) {
                assertTrue(!text.contains(value, ignoreCase = true), "$value in $text")
            }
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "X1")
        fun `an import needs its permission and the permission of the create`() {
            grantCompanyImporter()
            grantPeopleImporter()
            grant("clerk@main.example", "Parties.Companies.Create")
            val body = mapOf("dryRun" to true, "rows" to listOf(company("Acme")))

            // The clerk may create companies and not import them; the people importer neither.
            for (caller in listOf(clerk, nobody, peopleImporter)) {
                assertEquals(403, caller.post(COMPANIES, body).status)
            }
            val person = mapOf("dryRun" to true, "rows" to listOf(mapOf("firstName" to "A", "lastName" to "B")))
            assertEquals(403, companyImporter.post(PEOPLE, person).status)

            // A column that a create does not take is an error of the row, never ignored.
            val unknown = import(companyImporter, COMPANIES, true, company("Acme", "city" to "Brno"))
            assertEquals(listOf(Triple(1, "city", "Eolent.Validation.UnknownValue")), unknown.errors())
        }

        @Test
        @Trait("requirement", "IM1")
        @Trait("requirement", "C2")
        fun `a row with an address creates the company with it as the primary one`() {
            val address =
                arrayOf<Pair<String, Any?>>("addressLine1" to "Main 1", "addressCity" to "Brno", "addressPostalCode" to "60200")
            val row = company("Acme", *address, "addressCountry" to "cz")

            val refused =
                import(
                    admin,
                    COMPANIES,
                    false,
                    row,
                    company("No country", *address),
                    company("Wrong country", "country" to "CZ", *address, "addressCountry" to "Czechia"),
                )
            assertEquals(
                listOf(
                    Triple(2, "addressCountry", "Eolent.Validation.Required"),
                    Triple(3, "addressCountry", "Eolent.Validation.Invalid"),
                ),
                refused.errors(),
            )
            assertEquals(0, addresses())

            assertEquals(1, import(admin, COMPANIES, false, row).number("created"))
            assertEquals(1, addresses())
        }

        @Test
        @Trait("requirement", "C2")
        fun `a create with an address is refused with the pointer of the field and creates nothing`() {
            val values =
                company("Acme", "country" to "CZ", "addressLine1" to "Main 1", "addressCity" to "Brno")
            for ((country, code) in listOf(null to "Eolent.Validation.Required", "XXX" to "Eolent.Validation.Invalid")) {
                val refused = admin.post("/api/v1/companies", values + ("addressCountry" to country))
                assertEquals(400, refused.status)
                assertEquals(listOf("/addressCountry"), refused.pointers)
                assertEquals(listOf(code), refused.codes)
            }
            assertEquals(0, companies())

            val created = ok(admin.post("/api/v1/companies", values + ("addressCountry" to "cz")))
            val address = (created.body["addresses"] as List<*>).single() as Map<*, *>
            assertEquals(Triple("registeredOffice", "CZ", true), Triple(address["type"], address["country"], address["isPrimary"]))
            assertNull(address["line2"])
        }
    }
