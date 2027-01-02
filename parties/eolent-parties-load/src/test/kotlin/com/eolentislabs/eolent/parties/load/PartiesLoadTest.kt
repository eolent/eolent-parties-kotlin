package com.eolentislabs.eolent.parties.load

import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.load.FolderLoadSource
import com.eolentislabs.eolent.load.LoadKey
import com.eolentislabs.eolent.load.LoadMapping
import com.eolentislabs.eolent.load.LoadPlanRequest
import com.eolentislabs.eolent.load.LoadProgram
import com.eolentislabs.eolent.load.LoadRequest
import com.eolentislabs.eolent.load.LoadResult
import com.eolentislabs.eolent.load.LoadRunnerFactory
import com.eolentislabs.eolent.parties.application.ErasureService
import com.eolentislabs.eolent.parties.application.LegacyKeyHasher
import com.eolentislabs.eolent.parties.application.LoadPerson
import com.eolentislabs.eolent.parties.application.PartiesLoading
import com.eolentislabs.eolent.parties.domain.LegacyEntityTypes
import com.eolentislabs.eolent.parties.infrastructure.PartiesStores
import org.junit.jupiter.api.io.TempDir
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.ConfigurableApplicationContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.json.JsonMapper
import java.nio.file.Files
import java.nio.file.Path
import java.sql.DriverManager
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The application the load program is made of: Eolent's auto-configurations with the Parties module. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
open class LoadedApp

private val TENANT: UUID = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
private val KEY = LoadKey.fromBase64("ZW9sZW50LWNvbmZvcm1hbmNlLWxvYWQta2V5LTAwMDE=")

private val MAPPING =
    """
    { "mappingVersion": "1", "source": "old", "timeZone": "Europe/Prague",
      "entities": [
        { "target": "Parties.Company", "from": "firms", "key": ["id"],
          "fields": {
            "name": { "column": "name" }, "kind": { "column": "kind" }, "registrationNumber": { "column": "reg" }, "taxNumber": { "column": "vat" }, "country": { "column": "country" },
            "email": { "column": "email" }, "addressLine1": { "column": "street" }, "addressCity": { "column": "city" }, "addressCountry": { "column": "country" },
            "tradeName": { "column": "trade" }, "taxRegime": { "column": "regime" }, "stateRegistration": { "column": "state" } } },
        { "target": "Parties.CompanyAddress", "from": "places", "key": ["id"],
          "fields": { "companyId": { "ref": "Parties.Company", "column": "firm" }, "line1": { "column": "street" }, "city": { "column": "city" }, "country": { "column": "country" } } },
        { "target": "Parties.Person", "from": "people", "key": ["id"],
          "fields": { "firstName": { "column": "first" }, "lastName": { "column": "last" }, "email": { "column": "email" } } },
        { "target": "Parties.RelationshipName", "from": "roles", "key": ["id"],
          "fields": { "code": { "column": "code" }, "text": { "column": "label" }, "language": { "column": "lang" } } },
        { "target": "Parties.Membership", "from": "jobs", "key": ["id"],
          "fields": {
            "companyId": { "ref": "Parties.Company", "column": "firm" }, "personId": { "ref": "Parties.Person", "column": "person" },
            "relationshipNameId": { "ref": "Parties.RelationshipName", "column": "role" }, "relationshipCode": { "column": "code" },
            "position": { "column": "position" }, "validFrom": { "column": "since" }, "validTo": { "column": "until" },
            "reportsToMembershipId": { "ref": "Parties.Membership", "column": "boss" } },
          "later": ["reportsToMembershipId"] }
      ] }
    """.trimIndent()

/** One database server per test run (-Peolent.db), a new database on it for every test. */
private object Server {
    val image: String = System.getProperty("eolent.db")?.takeIf { it.isNotBlank() } ?: "postgres:18"
    private val isMySql = image.startsWith("mysql:")
    private val databases = AtomicInteger()

    val container: JdbcDatabaseContainer<*> by lazy {
        val db: JdbcDatabaseContainer<*> = if (isMySql) MySQLContainer(image) else PostgreSQLContainer(image)
        db.also { it.start() }
    }

    val user: String get() = if (isMySql) "root" else container.username

    fun create(): String {
        val name = "load_${databases.incrementAndGet()}"
        DriverManager.getConnection(container.jdbcUrl, user, container.password).use { connection ->
            connection.createStatement().use { it.execute("create database $name") }
        }
        return container.jdbcUrl.replaceFirst("/${container.databaseName}", "/$name")
    }
}

/** The load of an old system into the module (hub spec/load.md), on the database of the run. */
class PartiesLoadTest {
    @TempDir
    lateinit var folder: Path

    private val host: ConfigurableApplicationContext by lazy {
        LoadProgram
            .application(LoadedApp::class.java, PartiesLoadConfiguration::class.java)
            .run(
                "--spring.datasource.url=${Server.create()}",
                "--spring.datasource.username=${Server.user}",
                "--spring.datasource.password=${Server.container.password}",
            )
    }

    @AfterTest
    fun close() = host.close()

    private inline fun <reified T : Any> bean(): T = host.getBean(T::class.java)

    private fun write(
        table: String,
        vararg rows: Map<String, Any?>,
    ) {
        Files.writeString(folder.resolve("$table.json"), JsonMapper().writeValueAsString(rows.toList()))
    }

    private fun run(): LoadResult =
        bean<LoadRunnerFactory>().runner().run(LoadRequest(LoadMapping.parse(MAPPING), FolderLoadSource(folder), TENANT, KEY))

    private fun <T : Any> column(
        sql: String,
        type: Class<T>,
    ): List<T?> =
        JdbcClient
            .create(bean<DataSource>())
            .sql(sql)
            .query(type)
            .list()

    private fun count(table: String): Int = column("select count(*) from $table", Int::class.javaObjectType).single()!!

    private fun firm(
        id: Int,
        name: String,
        reg: String? = null,
        vat: String? = null,
        country: String? = "CZ",
        email: String? = null,
        street: String? = null,
        city: String? = null,
        trade: List<String>? = null,
    ) = mapOf(
        "trade" to trade?.get(0),
        "regime" to trade?.get(1),
        "state" to trade?.get(2),
        "id" to id,
        "name" to name,
        "kind" to "legalEntity",
        "reg" to reg,
        "vat" to vat,
        "country" to country,
        "email" to email,
        "street" to street,
        "city" to city,
    )

    private fun person(
        id: Int,
        first: String,
        last: String,
        email: String? = null,
    ) = mapOf("id" to id, "first" to first, "last" to last, "email" to email)

    private fun job(
        id: Int,
        firm: Int,
        person: Int,
        role: Int? = null,
        code: String? = null,
        since: String = "2020-01-01",
        boss: Int? = null,
        position: String? = null,
    ) = mapOf(
        "id" to id,
        "firm" to firm,
        "person" to person,
        "role" to role,
        "code" to code,
        "since" to since,
        "until" to null,
        "boss" to boss,
        "position" to position,
    )

    private fun writeSample() {
        write(
            "firms",
            firm(
                1,
                "Acme",
                "111",
                "CZ111",
                email = "office@acme.example",
                street = "Long 1",
                city = "Brno",
                trade = listOf("Acme Tools", "simplified", "SR-1"),
            ),
            firm(2, "Acme written again", "222", "CZ 111", country = "SK"),
            firm(3, "No country", "333", country = null),
            firm(4, "Bad mail", email = "not an address"),
            firm(5, "Same number", "111"),
            firm(6, "", "666"),
        )
        write("places", mapOf("id" to 1, "firm" to 1, "street" to "Short 2", "city" to "Praha", "country" to "CZ"))
        write(
            "people",
            person(1, "Jana", "Novak", "jana@example.com"),
            person(2, "Jana", "Novak"),
            person(3, "Petr", "Svoboda", "jana@example.com"),
            person(4, "Eva", "Mala"),
        )
        write("roles", mapOf("id" to 1, "code" to "driver", "label" to "Driver", "lang" to "en"))
        write(
            "jobs",
            job(1, 1, 1, role = 1, position = "Truck", boss = 2),
            job(2, 1, 4, role = 1),
            job(3, 1, 4, role = 1, since = "2021-01-01"),
            job(4, 1, 1, code = "employee"),
            job(5, 1, 1, code = "no-such-name"),
        )
    }

    @Test
    fun `G1 G4 a load writes what can be stored, marks the doubtful, refuses the rest, and a second run changes nothing`() {
        writeSample()

        val result = run()

        assertEquals(
            listOf(
                "Parties.Company old:firms:5 Parties.Company.RegistrationNumberExists",
                "Parties.Company old:firms:6 Eolent.Validation.Required",
                "Parties.Membership old:jobs:5 Parties.Membership.RelationshipNameNotFound",
                "Parties.Person old:people:3 Parties.Person.EmailExists",
            ),
            result.rejected.map { "${it.entity} ${it.legacyId} ${it.code}" }.sorted(),
        )
        assertEquals(
            listOf(
                "Parties.Company old:firms:2 Parties.Company.TaxNumberExists",
                "Parties.Company old:firms:3 Eolent.Validation.Required",
                "Parties.Company old:firms:4 Eolent.Validation.Invalid",
                "Parties.Membership old:jobs:3 Parties.Membership.Overlaps",
                "Parties.Person old:people:2 Parties.Person.NameExists",
            ),
            result.marked.map { "${it.entity} ${it.legacyId} ${it.code}" }.sorted(),
        )

        assertEquals(4, count("parties_company"))
        assertEquals(
            1,
            count("parties_company where trade_name = 'Acme Tools' and tax_regime = 'simplified' and state_registration = 'SR-1'"),
        )
        assertEquals(2, count("parties_company_address"))
        assertEquals(3, count("parties_person"))
        assertEquals(4, count("parties_membership"))
        assertEquals(
            listOf<String?>(null),
            column("select tax_claim from parties_company where legacy_id = 'old:firms:2'", String::class.java),
        )
        assertEquals(
            listOf<String?>("Long 1"),
            column("select line1 from parties_company_address where is_primary = true", String::class.java),
        )
        assertEquals(
            1,
            count(
                "parties_membership m join parties_membership boss on boss.id = m.reports_to_membership_id " +
                    "where m.legacy_id = 'old:jobs:1' and boss.legacy_id = 'old:jobs:2' and m.position = 'Truck'",
            ),
        )
        // Nothing leaves the process: the events in the outbox are the entries of the audit of the load only.
        assertEquals(0, count("eolent_outbox where json like '%\"parties.%'"))

        val second = run()

        assertEquals(listOf(0), second.entries.map { it.created + it.updated }.distinct())
        assertEquals(4, count("parties_company"))
        assertEquals(2, count("parties_company_address"))
        assertEquals(3, count("parties_person"))
        assertEquals(4, count("parties_membership"))
    }

    @Test
    fun `G1 G5 a changed old row changes the record, and an erased one never comes back`() {
        write("firms", firm(1, "Acme", "111"))
        write("places")
        write("people", person(1, "Jana", "Novak"), person(2, "Petr", "Svoboda"))
        write("roles")
        write("jobs", job(1, 1, 2, code = "employee"))
        run()
        // Erased before the first load, as an application that had imported it before would have left it.
        TenantContext.inTenant(TENANT) {
            bean<UnitOfWork>().run {
                bean<PartiesStores>().erasure.addTombstone(
                    LegacyEntityTypes.COMPANY,
                    bean<LegacyKeyHasher>().hash(LegacyEntityTypes.COMPANY, "old:firms:9"),
                    Instant.now(),
                )
            }
        }
        val novak =
            TenantContext.inTenant(TENANT) {
                bean<UnitOfWork>().run {
                    bean<PartiesStores>()
                        .people
                        .findNamesakes("jana novak", null)
                        .single()
                        .id
                }
            }
        TenantContext.inTenant(TENANT) { bean<ErasureService>().erasePerson(novak) { } }

        write("firms", firm(1, "Acme renamed", "111"), firm(9, "Forgotten"))
        write("jobs", job(1, 1, 2, code = "employee", position = "Buyer"))
        val result = run()

        assertEquals(
            listOf("Parties.Company old:firms:9 Parties.Legacy.Erased"),
            result.rejected.map { "${it.entity} ${it.legacyId} ${it.code}" },
        )
        assertEquals(listOf<String?>("Acme renamed"), column("select name from parties_company", String::class.java))
        assertEquals(listOf<String?>("Buyer"), column("select position from parties_membership", String::class.java))
        assertEquals(2, count("parties_person"))
        assertEquals(0, count("parties_person where first_name = 'Jana'"))
        assertEquals(1, result.entries.single { it.entity == "Parties.Person" }.erased)
    }

    @Test
    fun `a plan names the values that are one once they are stored`() {
        write(
            "firms",
            firm(1, "Acme", "12 34", "CZ-555"),
            firm(2, "Acme again", "1234", "cz 555"),
            firm(3, "Dash", "-", "."),
            firm(4, "Dot", ".", "-"),
            firm(5, "Abroad", "1234", "CZ555", country = "SK"),
        )
        listOf("places", "jobs").forEach { write(it) }
        write("people", person(1, "Jana", "Novak", "Jana@Example.com"), person(2, "Eva", "Mala", " jana@example.com"))
        write(
            "roles",
            mapOf("id" to 1, "code" to "driver", "label" to "Driver", "lang" to "en"),
            mapOf("id" to 2, "code" to "driver ", "label" to "Driver too", "lang" to "en"),
        )

        val plan =
            bean<LoadRunnerFactory>()
                .runner()
                .plan(LoadPlanRequest(LoadMapping.parse(MAPPING), FolderLoadSource(folder), TENANT))

        assertEquals(
            listOf(
                "code old:roles:1 old:roles:2",
                "country+registrationNumber old:firms:1 old:firms:2",
                "country+taxNumber old:firms:1 old:firms:2",
                "email old:people:1 old:people:2",
            ),
            plan.repeated.map { "${it.fields.joinToString("+")} ${it.legacyIds.joinToString(" ")}" }.sorted(),
        )
        val rejected = listOf("old:firms:2", "old:people:2", "old:roles:2")
        assertEquals(rejected, plan.rejected.map { it.legacyId.orEmpty() }.sorted())
        val result = run()
        assertEquals(rejected, result.rejected.map { it.legacyId.orEmpty() }.sorted())
        // The plan says the code that the run gives.
        assertEquals(
            result.rejected
                .filter { it.entity != "Parties.Company" }
                .map { it.code }
                .sorted(),
            plan.repeated
                .filter { it.entity != "Parties.Company" }
                .map { it.code }
                .sorted(),
        )
    }

    @Test
    fun `the loading operations refuse to run outside a load`() {
        assertFailsWith<IllegalStateException> {
            TenantContext.inTenant(TENANT) {
                bean<PartiesLoading>().createPerson(LoadPerson("Jana", "Novak"), "old:people:1") { _, _ -> }
            }
        }
    }
}
