package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditChanges
import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UniqueViolationException
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyNumber
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.PersonDistinctPair
import com.eolentislabs.eolent.parties.domain.RelationshipName
import tools.jackson.databind.node.JsonNodeFactory
import tools.jackson.databind.node.ObjectNode
import java.util.UUID

internal const val MODULE = "parties"

/** The version of a record: what the API shows as its ETag; a new one with every change. */
internal fun newVersion(): String = UUID.randomUUID().toString().replace("-", "")

internal fun notFound(): Nothing = throw NotFoundException()

/**
 * Where the use cases run: serializable transactions that are repeated when a unique index is raced (the repeat finds the winner and
 * answers with the full message).
 */
internal object PartiesTransactions {
    private const val ATTEMPTS = 3

    fun <T> run(
        unit: UnitOfWork,
        work: (Outbox) -> T,
    ): T {
        var attempt = 1
        while (true) {
            try {
                return unit.runSerializable(work)
            } catch (violation: UniqueViolationException) {
                if (attempt >= ATTEMPTS) map(violation)
                attempt++
            }
        }
    }

    // The unique indexes of the migrations that have a message of their own; any other index is the general
    // "someone else changed the same data".
    private val races =
        mapOf(
            "uq_parties_company_registration" to ("Parties.Company.RegistrationNumberRaced" to "registrationNumber"),
            "uq_parties_company_tax" to ("Parties.Company.TaxNumberRaced" to "taxNumber"),
            "uq_parties_company_tax_claim" to ("Parties.Company.TaxNumberRaced" to "taxNumber"),
            "uq_parties_company_number_type" to ("Parties.Company.NumberTypeRaced" to "type"),
            "uq_parties_company_number_value" to ("Parties.Company.NumberRaced" to "value"),
            "uq_parties_company_person" to ("Parties.Company.PersonLinkRaced" to "personId"),
            "uq_parties_person_email" to ("Parties.Person.EmailRaced" to "email"),
            "uq_parties_relationship_name_code" to ("Parties.RelationshipName.CodeRaced" to "code"),
        )

    fun map(violation: UniqueViolationException): Nothing {
        val name = violation.constraintName.orEmpty().substringAfterLast('.')
        val (code, field) = races[name] ?: ("Parties.Request.Conflict" to null)
        Refusals.refuse(code, field)
    }
}

/** The audit entries of the module's entities: change sets from the API-like shape of a record, less what changes with every change. */
internal class PartiesAudit(
    private val trail: AuditTrail?,
) {
    fun change(
        outbox: Outbox,
        entity: String,
        kind: AuditKind,
        id: UUID,
        before: ObjectNode?,
        after: ObjectNode?,
    ) {
        trail?.recordChange(outbox, MODULE, entity, kind, id.toString(), AuditChanges.between(before, after, SENSITIVE[entity].orEmpty()))
    }

    // A confirmed pair has a key of two people, so its entry names no single resource: it says in its changes who is in the
    // pair, who confirmed it and when. Ids and a time only, no name (PRD D3).
    fun confirmed(
        outbox: Outbox,
        pair: PersonDistinctPair,
    ) {
        trail?.recordChange(outbox, MODULE, "PersonDistinctPair", AuditKind.CREATE, null, AuditChanges.between(null, snapshot(pair)))
    }

    // The entry of a removed row of a pair: as for every delete it has no changes, and with a key of two people it names no
    // resource, so it says that a confirmation was removed, when and by whom.
    fun pairRemoved(outbox: Outbox) {
        trail?.recordChange(outbox, MODULE, "PersonDistinctPair", AuditKind.DELETE, null)
    }

    companion object {
        // The `sensitiveProperties` of the module's manifest (PRD D3: the log holds no personal fact of a party); a test compares them.
        val SENSITIVE =
            mapOf(
                "Company" to
                    listOf(
                        "name",
                        "registrationNumber",
                        "taxNumber",
                        "taxKey",
                        "taxClaim",
                        "email",
                        "phone",
                        "note",
                        "tradeName",
                        "taxRegime",
                        "stateRegistration",
                    ),
                "CompanyAddress" to listOf("line1", "line2", "city", "postalCode", "region"),
                "CompanyNumber" to listOf("value", "valueKey", "label"),
                "Person" to listOf("firstName", "lastName", "title", "email", "phone", "note"),
                "Membership" to listOf("position"),
            )

        private fun node(vararg properties: Pair<String, Any?>): ObjectNode {
            val node = JsonNodeFactory.instance.objectNode()
            for ((name, value) in properties) node.put(name, value?.toString())
            return node
        }

        fun snapshot(c: Company): ObjectNode =
            node(
                "id" to c.id,
                "kind" to c.kind,
                "name" to c.name,
                "registrationNumber" to c.registrationNumber,
                "taxNumber" to c.taxNumber,
                "taxKey" to c.taxKey,
                "taxClaim" to c.taxClaim,
                "country" to c.country,
                "email" to c.email,
                "phone" to c.phone,
                "language" to c.language,
                "note" to c.note,
                "personId" to c.personId,
                "tradeName" to c.tradeName,
                "taxRegime" to c.taxRegime,
                "stateRegistration" to c.stateRegistration,
                "status" to c.status,
                "erasedAt" to c.erasedAt,
                "createdAt" to c.createdAt,
            )

        fun snapshot(a: CompanyAddress): ObjectNode =
            node(
                "id" to a.id,
                "companyId" to a.companyId,
                "type" to a.type,
                "line1" to a.line1,
                "line2" to a.line2,
                "city" to a.city,
                "postalCode" to a.postalCode,
                "region" to a.region,
                "country" to a.country,
                "isPrimary" to a.isPrimary,
                "createdAt" to a.createdAt,
            )

        fun snapshot(n: CompanyNumber): ObjectNode =
            node(
                "id" to n.id,
                "companyId" to n.companyId,
                "type" to n.type,
                "value" to n.value,
                "valueKey" to n.valueKey,
                "country" to n.country,
                "label" to n.label,
                "uniqueScope" to n.uniqueScope,
                "createdAt" to n.createdAt,
            )

        fun snapshot(p: Person): ObjectNode =
            node(
                "id" to p.id,
                "firstName" to p.firstName,
                "lastName" to p.lastName,
                "title" to p.title,
                "email" to p.email,
                "phone" to p.phone,
                "language" to p.language,
                "note" to p.note,
                "status" to p.status,
                "erasedAt" to p.erasedAt,
                "createdAt" to p.createdAt,
            )

        fun snapshot(p: PersonDistinctPair): ObjectNode =
            node("personAId" to p.personAId, "personBId" to p.personBId, "confirmedBy" to p.confirmedBy, "confirmedAt" to p.confirmedAt)

        fun snapshot(m: Membership): ObjectNode =
            node(
                "id" to m.id,
                "companyId" to m.companyId,
                "personId" to m.personId,
                "relationshipNameId" to m.relationshipNameId,
                "position" to m.position,
                "validFrom" to m.validFrom,
                "validTo" to m.validTo,
                "reportsToMembershipId" to m.reportsToMembershipId,
                "createdAt" to m.createdAt,
            )

        fun snapshot(n: RelationshipName): ObjectNode =
            node("id" to n.id, "code" to n.code, "isActive" to n.isActive, "createdAt" to n.createdAt)
                .also { node -> node.putObject("texts").also { texts -> n.texts.toSortedMap().forEach { (k, v) -> texts.put(k, v) } } }
    }
}
