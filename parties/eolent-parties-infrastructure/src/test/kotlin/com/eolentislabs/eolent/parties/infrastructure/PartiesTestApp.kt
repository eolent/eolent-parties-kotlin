package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.data.ModuleSchema
import com.eolentislabs.eolent.kernel.events.EventEnvelopeFactory
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.ids.UuidV7Generator
import com.eolentislabs.eolent.kernel.manifest.ManifestReader
import com.eolentislabs.eolent.kernel.modules.ModuleSet
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.application.CompanyService
import com.eolentislabs.eolent.parties.application.ErasureService
import com.eolentislabs.eolent.parties.application.MembershipService
import com.eolentislabs.eolent.parties.application.PartyWriterService
import com.eolentislabs.eolent.parties.application.PersonService
import com.eolentislabs.eolent.parties.application.RelationshipNameService
import jakarta.persistence.EntityManager
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.test.context.DynamicPropertyRegistry
import org.testcontainers.containers.JdbcDatabaseContainer
import org.testcontainers.mysql.MySQLContainer
import org.testcontainers.postgresql.PostgreSQLContainer
import java.nio.ByteBuffer
import java.time.Clock
import java.util.UUID

private val EVENTS =
    listOf("company.created", "company.updated", "company.deactivated", "company.reactivated", "company.erased") +
        listOf("person.created", "person.updated", "person.deactivated", "person.reactivated", "person.erased") +
        listOf("membership.created", "membership.updated", "membership.ended")

/** The application of the data tests: Boot's auto-configuration with Eolent's, the module's tables and stores, on one real database. */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
open class PartiesTestApp {
    @Bean
    open fun partiesSchema(): ModuleSchema = ModuleSchema("parties")

    @Bean
    open fun partiesEvents(): EventEnvelopeFactory {
        val events = EVENTS.joinToString(",") { """{ "name": "parties.$it", "direction": "publishes", "entity": "Company" }""" }
        val manifest =
            ManifestReader.read(
                """{ "manifestVersion": "0.2", "name": "parties", "version": "1.0.0",
                    "entities": [{ "name": "Company" }], "events": [$events] }""",
                "parties",
            )
        return EventEnvelopeFactory(ModuleSet.of(listOf(manifest)), UuidV7Generator(Clock.systemUTC()), Clock.systemUTC())
    }

    @Bean
    open fun partiesStores(em: EntityManager): PartiesStores = PartiesStores(em)

    @Bean
    open fun partiesIds(): IdGenerator = UuidV7Generator(Clock.systemUTC())
}

/** The services of the module over the real stores, as the API layer wires them. */
class PartiesServices(
    stores: PartiesStores,
    unit: UnitOfWork,
    ids: IdGenerator,
    clock: Clock,
    confirmer: UUID? = UUID(9, 9),
) {
    val names = RelationshipNameService(stores.relationshipNames, unit, ids, clock)
    val companies = CompanyService(stores.companies, stores.people, unit, ids, clock, {})
    val people = PersonService(stores.people, unit, ids, clock, { confirmer })
    val memberships =
        MembershipService(stores.memberships, stores.companies, stores.people, stores.relationshipNames, names, unit, ids, clock)
    val erasure =
        ErasureService(
            stores.companies,
            stores.people,
            stores.erasure,
            { type, id -> "h:$type:$id" },
            unit,
            clock,
            stores.memberships,
        )
    val writer = PartyWriterService(people, companies, memberships, names, stores.relationshipNames)
}

/** The database of this run: -Peolent.db=postgres:18 (or mysql:9.7); one container for every test class. */
object PartiesDatabase {
    val image: String = System.getProperty("eolent.db")?.takeIf { it.isNotBlank() } ?: "postgres:18"
    val isMySql: Boolean = image.startsWith("mysql:")

    private val container: JdbcDatabaseContainer<*> by lazy {
        val db: JdbcDatabaseContainer<*> =
            when {
                image.startsWith("postgres:") -> PostgreSQLContainer(image)
                isMySql -> MySQLContainer(image)
                else -> error("Unknown database image $image")
            }
        db.also { it.start() }
    }

    /** An empty database of its own beside the one of the other tests, as a connection of an administrator. */
    fun fresh(name: String): DriverManagerDataSource {
        val user = if (isMySql) "root" else container.username
        val admin = DriverManagerDataSource(container.jdbcUrl, user, container.password)
        JdbcTemplate(admin).execute("create database $name")
        val url = container.jdbcUrl.replace("/${container.databaseName}", "/$name")
        return DriverManagerDataSource(url, user, container.password)
    }

    fun register(registry: DynamicPropertyRegistry) {
        registry.add("spring.datasource.url") { container.jdbcUrl }
        registry.add("spring.datasource.username") { container.username }
        registry.add("spring.datasource.password") { container.password }
        registry.add("spring.flyway.enabled") { "false" }
        registry.add("spring.jpa.open-in-view") { "false" }
        registry.add("eolent.data.outbox.dispatch") { "false" }
    }

    /** A UUID as raw JDBC binds it: MySQL keeps UUIDs as binary(16), so the driver needs the bytes. */
    fun bind(uuid: UUID): Any =
        if (isMySql) {
            ByteBuffer
                .allocate(16)
                .putLong(uuid.mostSignificantBits)
                .putLong(uuid.leastSignificantBits)
                .array()
        } else {
            uuid
        }
}
