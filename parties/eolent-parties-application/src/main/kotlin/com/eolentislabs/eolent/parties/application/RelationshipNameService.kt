package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.domain.RelationshipName
import com.eolentislabs.eolent.parties.domain.StartingRelationshipNames
import java.time.Clock
import java.util.Locale
import java.util.UUID

/** The use cases of the relationship names of a tenant (PRD R1, R2). */
public class RelationshipNameService(
    private val store: RelationshipNameStore,
    private val unit: UnitOfWork,
    private val ids: IdGenerator,
    private val clock: Clock,
    audit: AuditTrail? = null,
) {
    private val audit = PartiesAudit(audit)

    /** Adds the starting set when the tenant has no relationship name yet, and answers the active names. Safe to repeat. */
    public fun seed(): List<RelationshipName> {
        PartiesTransactions.run(unit) { outbox -> ensureStartingSet(outbox) }
        return store.list(false)
    }

    /** Adds the starting set inside the work of another use case (no names yet). */
    internal fun ensureStartingSet(outbox: Outbox) {
        if (store.count() > 0) return
        val now = clock.instant()
        for ((code, english) in StartingRelationshipNames.all) {
            val name = RelationshipName(ids.next(), now)
            name.code = code
            name.texts["en"] = english
            name.version = newVersion()
            store.add(name)
            audit.change(outbox, "RelationshipName", AuditKind.CREATE, name.id, null, PartiesAudit.snapshot(name))
        }
    }

    public fun list(includeDeactivated: Boolean): List<RelationshipName> = store.list(includeDeactivated)

    public fun getRequired(id: UUID): RelationshipName = store.find(id) ?: notFound()

    public fun create(request: CreateRelationshipName): RelationshipName =
        PartiesTransactions.run(unit) { outbox ->
            request.validate()
            ensureStartingSet(outbox)
            val code = request.code!!.trim()
            store.findByCode(code)?.let {
                throw ValidationException(listOf(Refusals.duplicate("Parties.RelationshipName.CodeExists", "code", it)))
            }
            val name = RelationshipName(ids.next(), clock.instant())
            name.code = code
            for ((language, text) in request.texts!!) name.texts[language(language)] = text.trim()
            name.version = newVersion()
            store.add(name)
            audit.change(outbox, "RelationshipName", AuditKind.CREATE, name.id, null, PartiesAudit.snapshot(name))
            name
        }

    /** Renames: [texts] maps a language to its display name, null removes a language. The code does not change. */
    public fun rename(
        id: UUID,
        texts: Map<String, String?>,
        precondition: (RelationshipName) -> Unit,
    ): RelationshipName =
        PartiesTransactions.run(unit) { outbox ->
            val name = getRequired(id).also(precondition)
            val before = PartiesAudit.snapshot(name)
            val after = LinkedHashMap(name.texts)
            for ((given, text) in texts) {
                if (given.isBlank() || given.length > CreateRelationshipName.LANGUAGE ||
                    (text != null && (text.isBlank() || text.length > CreateRelationshipName.TEXT))
                ) {
                    Refusals.invalid("texts")
                }
                val language = language(given)
                if (text == null) after.remove(language) else after[language] = text.trim()
            }
            if (after.isEmpty()) throw ValidationException.of(PlatformErrors.Items.REQUIRED, Refusals.pointer("texts"))
            name.texts.clear()
            name.texts.putAll(after)
            touch(outbox, name, before)
            name
        }

    public fun deactivate(
        id: UUID,
        precondition: (RelationshipName) -> Unit,
    ): RelationshipName = setActive(id, false, precondition)

    public fun reactivate(
        id: UUID,
        precondition: (RelationshipName) -> Unit,
    ): RelationshipName = setActive(id, true, precondition)

    private fun setActive(
        id: UUID,
        active: Boolean,
        precondition: (RelationshipName) -> Unit,
    ): RelationshipName =
        PartiesTransactions.run(unit) { outbox ->
            val name = getRequired(id).also(precondition)
            if (name.isActive != active) {
                val before = PartiesAudit.snapshot(name)
                name.isActive = active
                touch(outbox, name, before)
            }
            name
        }

    private fun touch(
        outbox: Outbox,
        name: RelationshipName,
        before: tools.jackson.databind.node.ObjectNode,
    ) {
        name.updatedAt = clock.instant()
        name.version = newVersion()
        store.save(name)
        audit.change(outbox, "RelationshipName", AuditKind.UPDATE, name.id, before, PartiesAudit.snapshot(name))
    }

    // A language tag is kept in lower case: a database that compares text without regard to case would see "en" and "EN" as one key.
    private fun language(tag: String): String = tag.trim().lowercase(Locale.ROOT)
}
