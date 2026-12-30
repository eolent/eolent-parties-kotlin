package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.parties.domain.PartyText
import org.flywaydb.core.Flyway
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The migration V3 on a database that already has rows, on every database of the CI matrix. */
class PartiesUpgradeTest {
    private val tenantA = UUID(10, 0)
    private val tenantB = UUID(11, 0)
    private val at = Instant.parse("2026-01-01T00:00:00Z")

    private fun flyway(
        source: DriverManagerDataSource,
        target: String = "latest",
    ): Flyway =
        Flyway
            .configure()
            .dataSource(source)
            .locations("classpath:db/eolent-modules/parties/" + if (PartiesDatabase.isMySql) "mysql" else "postgresql")
            .table("eolent_parties_schema_history")
            .target(target)
            .load()

    private fun bind(id: UUID) = PartiesDatabase.bind(id)

    private data class Old(
        val id: UUID,
        val tenant: UUID,
        val name: String,
        val country: String?,
        val number: String?,
        val minute: Long,
    )

    private fun insert(
        jdbc: JdbcTemplate,
        rows: List<Old>,
    ) {
        val sql =
            "insert into parties_company (id, tenant_id, name, kind, country, tax_number, status, etag, created_at, updated_at, " +
                "lock_version) values (?, ?, ?, 'legalEntity', ?, ?, 'active', 'e', ?, ?, 0)"
        jdbc.batchUpdate(
            sql,
            rows.map {
                val time = Timestamp.from(at.plusSeconds(it.minute * 60))
                arrayOf<Any?>(bind(it.id), bind(it.tenant), it.name, it.country, it.number, time, time)
            },
        )
    }

    // Every case of the comparison form, more pairs of duplicates than one batch, and another tenant with the same numbers.
    private fun oldRows(): List<Old> {
        val special =
            listOf(
                "CZ" to "12345678",
                "CZ" to "CZ12345678",
                "SK" to "CZ12345678",
                "GR" to "123",
                "GR" to "EL123",
                "GB" to "GB999",
                "GB" to "XI999",
                "GB" to "999",
                "ES" to "ESX1234567R",
                "ES" to "X1234567R",
                "NL" to "NL123456789B01",
                "CZ" to "SKABC",
                "CH" to "123",
                "CZ" to "CZ1",
                "CZ" to "XI5",
                "CZ" to "GB7",
            )
        val rows = mutableListOf<Old>()
        special.forEachIndexed { i, (country, number) ->
            rows += Old(UUID(1, i.toLong()), tenantA, "Special $i", country, number, i.toLong())
        }
        // Pairs: the newer one has the smaller id, so the holder is chosen by the time of creation.
        repeat(PAIRS) { i ->
            rows += Old(UUID(2, 2L * i), tenantA, "Newer $i", "AT", "ATU$i", 2000L)
            rows += Old(UUID(2, 2L * i + 1), tenantA, "Older $i", "AT", "U$i", 1000L)
        }
        // Created at the same time: the smaller id holds.
        rows += Old(UUID(3, 1), tenantA, "Twin 1", "PL", "555", 1L)
        rows += Old(UUID(3, 2), tenantA, "Twin 2", "PL", "PL555", 1L)
        rows += Old(UUID(4, 0), tenantA, "No number", null, null, 0L)
        rows += Old(UUID(4, 1), tenantB, "Other tenant", "CZ", "12345678", 0L)
        return rows
    }

    private fun oldMemberships(jdbc: JdbcTemplate): List<UUID> {
        val time = Timestamp.from(at)
        val name = UUID(5, 0)
        jdbc.update(
            "insert into parties_relationship_name (id, tenant_id, code, is_active, etag, created_at, updated_at, lock_version) " +
                "values (?, ?, 'employee', true, 'e', ?, ?, 0)",
            bind(name),
            bind(tenantA),
            time,
            time,
        )
        return listOf(true, false).mapIndexed { i, erased ->
            val person = UUID(6, i.toLong())
            jdbc.update(
                "insert into parties_person (id, tenant_id, first_name, last_name, name_key, status, erased_at, etag, created_at, " +
                    "updated_at, lock_version) values (?, ?, 'a', 'b', 'a b', 'active', ?, 'e', ?, ?, 0)",
                bind(person),
                bind(tenantA),
                time.takeIf { erased },
                time,
                time,
            )
            val membership = UUID(7, i.toLong())
            jdbc.update(
                "insert into parties_membership (id, tenant_id, company_id, person_id, relationship_name_id, position, valid_from, " +
                    "etag, created_at, updated_at, lock_version) values (?, ?, ?, ?, ?, 'Head', ?, 'e', ?, ?, 0)",
                bind(membership),
                bind(tenantA),
                bind(UUID(1, 0)),
                bind(person),
                bind(name),
                java.sql.Date.valueOf("2020-01-01"),
                time,
                time,
            )
            membership
        }
    }

    private fun keys(jdbc: JdbcTemplate): Map<String, Pair<String?, String?>> =
        jdbc
            .query("select name, tax_key, tax_claim from parties_company") { r, _ ->
                r.getString(1) to (r.getString(2) to r.getString(3))
            }.toMap()

    private fun verify(
        jdbc: JdbcTemplate,
        rows: List<Old>,
        memberships: List<UUID>,
    ) {
        val stored = keys(jdbc)
        rows.forEach { assertEquals(PartyText.taxKey(it.country, it.number), stored.getValue(it.name).first, it.name) }
        val holders =
            rows
                .filter { it.number != null }
                .groupBy { it.tenant to PartyText.taxKey(it.country, it.number) }
                .map { (_, same) -> same.minWith(compareBy({ it.minute }, { it.id.toString() })).name }
                .toSet()
        assertEquals(holders, stored.filterValues { it.second != null }.keys)
        stored.values.filter { it.second != null }.forEach { assertEquals(it.first, it.second) }

        val positions =
            memberships.map { id ->
                jdbc.queryForObject(
                    "select position, etag, lock_version from parties_membership where id = ?",
                    { r, _ -> Triple(r.getString(1), r.getString(2), r.getLong(3)) },
                    bind(id),
                )
            }
        assertNull(positions[0].first)
        assertNotEquals("e", positions[0].second)
        assertEquals(1, positions[0].third)
        assertEquals(Triple<String?, String, Long>("Head", "e", 0), positions[1])
        assertEquals(0, jdbc.queryForObject("select count(*) from parties_company_number", Int::class.java))
    }

    @Test
    @Trait("requirement", "C6")
    @Trait("requirement", "D6")
    fun `the upgrade keys old rows over duplicates, the oldest holds, and positions of erased people are cleared`() {
        val source = PartiesDatabase.fresh("upgrade_whole")
        flyway(source, "2").migrate()
        val jdbc = JdbcTemplate(source)
        val rows = oldRows()
        insert(jdbc, rows)
        val memberships = oldMemberships(jdbc)
        flyway(source).migrate()
        verify(jdbc, rows, memberships)
    }

    @Test
    @Trait("requirement", "C6")
    fun `an upgrade that failed half way is repaired and run again`() {
        val source = PartiesDatabase.fresh("upgrade_retried")
        flyway(source, "2").migrate()
        val jdbc = JdbcTemplate(source)
        val rows = oldRows()
        insert(jdbc, rows)
        val memberships = oldMemberships(jdbc)
        // Fails in the data, after the columns and the table: at a row of the last batch of the keys.
        val last = "Older ${PAIRS - 1}"
        if (PartiesDatabase.isMySql) {
            jdbc.execute(
                "create trigger stop_upgrade before update on parties_company for each row begin " +
                    "if old.name = '$last' then signal sqlstate '45000'; end if; end",
            )
        } else {
            jdbc.execute(
                "create function stop_upgrade() returns trigger language plpgsql as " +
                    "'begin if old.name = ''$last'' then raise exception ''stop''; end if; return new; end'",
            )
            jdbc.execute("create trigger stop_upgrade before update on parties_company for each row execute function stop_upgrade()")
        }
        assertFailsWith<Exception> { flyway(source).migrate() }
        if (PartiesDatabase.isMySql) {
            // MySQL has kept what was done before the failure; PostgreSQL has kept nothing.
            val filled = keys(jdbc).values.count { it.first != null }
            assertTrue(filled >= 1000 && filled < rows.count { it.number != null }, "$filled")
            jdbc.execute("drop trigger stop_upgrade")
            flyway(source).repair()
        } else {
            jdbc.execute("drop trigger stop_upgrade on parties_company")
        }
        flyway(source).migrate()
        verify(jdbc, rows, memberships)
    }

    private companion object {
        const val PAIRS = 1200
    }
}
