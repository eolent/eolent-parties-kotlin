package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.parties.contracts.LegacyResolution
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MigrationServiceTest {
    private val w = World()
    private val legacy =
        object : LegacyStore {
            val ids = mutableMapOf<Pair<String, String>, UUID>()

            override fun find(
                entityType: String,
                legacyId: String,
            ) = ids[entityType to legacyId]

            override fun get(
                entityType: String,
                id: UUID,
            ): String? =
                when {
                    entityType == "person" && w.peopleStore.rows[id]?.isErased == true -> {
                        LegacyStore.RECORD_ERASED
                    }

                    entityType == "person" && id !in w.peopleStore.rows -> {
                        LegacyStore.RECORD_MISSING
                    }

                    else -> {
                        ids.entries
                            .firstOrNull { it.value == id }
                            ?.key
                            ?.second
                    }
                }

            override fun set(
                entityType: String,
                id: UUID,
                legacyId: String,
            ) {
                ids[entityType to legacyId] = id
            }
        }
    private val migration = MigrationService(legacy, w.erasureStore, w.hasher, { }, w.unit)

    @Test
    @Trait("requirement", "G1")
    @Trait("requirement", "G2")
    fun `an identifier is attached once and resolves`() {
        val person = w.people.create(CreatePerson("Jan", "Nowak"))
        assertEquals(LegacyResolution.NOT_FOUND, migration.resolve("person", "A1"))
        migration.attachLegacyId("person", person.id, "A1")
        migration.attachLegacyId("person", person.id, "A1")
        assertEquals(LegacyResolution(person.id, false), migration.resolve("person", "A1"))
        val other = w.people.create(CreatePerson("Eva", "Kral"))
        assertEquals(
            listOf("Parties.Legacy.InUse"),
            assertFailsWith<ValidationException> {
                migration.attachLegacyId("person", other.id, "A1")
            }.items.map { it.code.value },
        )
    }

    @Test
    @Trait("requirement", "G3")
    fun `an erased record is reported, never attached again`() {
        val person = w.people.create(CreatePerson("Jan", "Nowak"))
        w.peopleStore.find(person.id)!!.legacyId = "A1"
        w.erasure.erasePerson(person.id, w.none)
        assertEquals(LegacyResolution(null, true), migration.resolve("person", "A1"))
        val other = w.people.create(CreatePerson("Eva", "Kral"))
        assertEquals(
            listOf("Parties.Legacy.Erased"),
            assertFailsWith<ValidationException> {
                migration.attachLegacyId("person", other.id, "A1")
            }.items.map { it.code.value },
        )
        assertEquals(
            listOf("Parties.Legacy.RecordErased"),
            assertFailsWith<ValidationException> {
                migration.attachLegacyId("person", person.id, "B")
            }.items.map { it.code.value },
        )
        assertFailsWith<NotFoundException> { migration.attachLegacyId("person", UUID(4, 4), "B") }
    }

    @Test
    fun `the arguments are checked`() {
        assertFailsWith<ValidationException> { migration.resolve("invoice", "A") }
        assertFailsWith<ValidationException> { migration.resolve("person", "") }
        assertFailsWith<ValidationException> { migration.resolve("person", "a\nb") }
    }
}
