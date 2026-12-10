package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.contracts.LegacyResolution
import com.eolentislabs.eolent.parties.contracts.PartiesMigration
import com.eolentislabs.eolent.parties.domain.LegacyEntityTypes
import java.util.UUID

/** Legacy identifiers for a data migration (PRD G1 to G3): look up by the identifier of the old system, attach one to a record. */
public class MigrationService(
    private val legacy: LegacyStore,
    private val erasure: ErasureStore,
    private val hasher: LegacyKeyHasher,
    private val guard: MigrationGuard,
    private val unit: UnitOfWork,
) : PartiesMigration {
    override fun resolve(
        entityType: String,
        legacyId: String,
    ): LegacyResolution {
        guard.require()
        check(entityType, legacyId)
        legacy.find(entityType, legacyId)?.let { return LegacyResolution(it, false) }
        return if (erasure.hasTombstone(
                entityType,
                hasher.hash(entityType, legacyId),
            )
        ) {
            LegacyResolution(null, true)
        } else {
            LegacyResolution.NOT_FOUND
        }
    }

    override fun attachLegacyId(
        entityType: String,
        id: UUID,
        legacyId: String,
    ) {
        guard.require()
        check(entityType, legacyId)
        PartiesTransactions.run(unit) {
            val current = legacy.get(entityType, id)
            if (current == LegacyStore.RECORD_MISSING) notFound()
            if (current == LegacyStore.RECORD_ERASED) Refusals.refuse("Parties.Legacy.RecordErased", "id")
            if (current == legacyId) return@run
            legacy.find(entityType, legacyId)?.takeIf { it != id }?.let {
                throw com.eolentislabs.eolent.kernel.errors.ValidationException(
                    listOf(Refusals.duplicate("Parties.Legacy.InUse", "legacyId", it)),
                )
            }
            if (erasure.hasTombstone(entityType, hasher.hash(entityType, legacyId))) Refusals.refuse("Parties.Legacy.Erased", "legacyId")
            legacy.set(entityType, id, legacyId)
        }
    }

    private fun check(
        entityType: String,
        legacyId: String,
    ) {
        if (entityType !in LegacyEntityTypes.all || legacyId.isEmpty() || legacyId.length > MAX_LENGTH ||
            legacyId.isBlank() || legacyId.any { it.isISOControl() }
        ) {
            Refusals.invalid("legacyId")
        }
    }

    public companion object {
        public const val MAX_LENGTH: Int = 100
    }
}
