package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.audit.AuditKind
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.contracts.AddressInfo
import com.eolentislabs.eolent.parties.contracts.CompanyInfo
import com.eolentislabs.eolent.parties.contracts.CompanyLookup
import com.eolentislabs.eolent.parties.contracts.CompanyNumberInfo
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyNumber
import com.eolentislabs.eolent.parties.domain.CompanyNumberTypes
import com.eolentislabs.eolent.parties.domain.PartyStatuses
import java.time.Clock
import java.util.UUID

/** The data of the company events (`parties.company.*`). */
public data class CompanyEventData(
    val companyId: UUID,
    val kind: String,
)

/**
 * The use cases of companies, their addresses and further numbers (PRD C1 to C8, D1), and the company lookup other
 * modules use.
 */
public class CompanyService(
    private val store: CompanyStore,
    private val people: PersonStore,
    private val unit: UnitOfWork,
    private val ids: IdGenerator,
    private val clock: Clock,
    private val linkGuard: PersonLinkGuard,
    audit: AuditTrail? = null,
) : CompanyLookup {
    private val audit = PartiesAudit(audit)

    /** Creates a company; refuses a duplicate registration or tax number, and a link to a person that a change refuses. */
    public fun create(request: CreateCompany): Company =
        PartiesTransactions.run(unit) { outbox -> createIn(outbox, request, ids.next()) }

    // The create with an id the caller chose (PRD K6): a record of the current tenant with this id is returned as it is.
    internal fun createWithId(
        id: UUID,
        request: CreateCompany,
    ): Company = PartiesTransactions.run(unit) { outbox -> store.find(id) ?: createIn(outbox, request, id) }

    private fun createIn(
        outbox: Outbox,
        request: CreateCompany,
        id: UUID,
    ): Company {
        val draft = CompanyDraft.from(request)
        draft.validate()
        val company = Company(id, clock.instant())
        draft.applyTo(company)
        refuseDuplicates(company, company.taxKey != null)
        company.taxClaim = company.taxKey
        company.personId?.let { checkPersonLink(company, it) }
        company.version = newVersion()
        store.add(company)
        publish(outbox, CREATED, company)
        audit.change(outbox, "Company", AuditKind.CREATE, company.id, null, PartiesAudit.snapshot(company))
        return company
    }

    /** The company, or `404`. */
    public fun getRequired(id: UUID): Company = store.find(id) ?: notFound()

    /** Changes a company by a JSON Merge Patch; [precondition] runs on the loaded company before the body is looked at (`If-Match`). */
    public fun update(
        id: UUID,
        body: Any?,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val patch = MergePatch.read(body, CompanyDraft.PATCH_NAMES)
            patch.throwIfInvalid()
            val draft = CompanyDraft.from(company, patch)
            draft.validate()
            // The checks run on a copy, so a refused change leaves the loaded company as it was.
            val candidate = Company(company.id, company.createdAt)
            draft.applyTo(candidate)
            val linked = candidate.personId
            if (linked != null && linked != company.personId) checkPersonLink(company, linked)
            // C6 checks a change of the number or the country. The holder of a number may rewrite it in another spelling
            // of the same comparison form, whatever duplicates it still has.
            val checkTaxKey =
                (candidate.taxNumber to candidate.country) != (company.taxNumber to company.country) &&
                    candidate.taxKey != null &&
                    candidate.taxKey != company.taxClaim
            if (Triple(candidate.registrationNumber, candidate.taxNumber, candidate.country) !=
                Triple(company.registrationNumber, company.taxNumber, company.country)
            ) {
                refuseDuplicates(candidate, checkTaxKey)
            }
            // Who holds the number after this save: a number that passed the check is claimed; a duplicate from before
            // C6 claims its number only when the holder has given it up.
            var claim = candidate.taxKey
            if (claim != null && claim != company.taxClaim && !checkTaxKey && store.isTaxClaimed(claim, company.id)) {
                claim = null
            }
            val before = PartiesAudit.snapshot(company)
            draft.applyTo(company)
            company.taxClaim = claim
            touch(outbox, company, before)
            company
        }

    public fun deactivate(
        id: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            // An erased company is deactivated already: deactivating it changes nothing and succeeds (PRD D3).
            val company = getRequired(id).also(precondition)
            if (company.isActive) {
                val before = PartiesAudit.snapshot(company)
                company.status = PartyStatuses.DEACTIVATED
                touch(outbox, company, before, DEACTIVATED)
            }
            company
        }

    public fun reactivate(
        id: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            if (!company.isActive) {
                val before = PartiesAudit.snapshot(company)
                company.status = PartyStatuses.ACTIVE
                touch(outbox, company, before, REACTIVATED)
            }
            company
        }

    /** Adds an address; the first one, or one sent as primary, is the primary address. Answers with the company. */
    public fun addAddress(
        id: UUID,
        request: CreateAddress,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val draft = AddressDraft.from(request)
            draft.validate()
            val address = CompanyAddress(ids.next(), company.id, clock.instant())
            draft.applyTo(address)
            val primary = company.addresses.isEmpty() || request.isPrimary
            clearPrimary(company, primary)
            address.isPrimary = primary
            company.addresses.add(address)
            audit.change(outbox, "CompanyAddress", AuditKind.CREATE, address.id, null, PartiesAudit.snapshot(address))
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    public fun updateAddress(
        id: UUID,
        addressId: UUID,
        body: Any?,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val address = company.addresses.singleOrNull { it.id == addressId } ?: notFound()
            val patch = MergePatch.read(body, AddressDraft.PATCH_NAMES, AddressDraft.PATCH_BOOLEANS)
            patch.throwIfInvalid()
            if (patch.get("isPrimary") == "false" &&
                address.isPrimary
            ) {
                Refusals.refuse("Parties.Address.PrimaryCannotBeCleared", "isPrimary")
            }
            val draft = AddressDraft.from(address, patch)
            draft.validate()
            val before = PartiesAudit.snapshot(address)
            draft.applyTo(address)
            if (patch.get("isPrimary") == "true" && !address.isPrimary) {
                clearPrimary(company, true)
                address.isPrimary = true
            }
            audit.change(outbox, "CompanyAddress", AuditKind.UPDATE, address.id, before, PartiesAudit.snapshot(address))
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    public fun removeAddress(
        id: UUID,
        addressId: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val address = company.addresses.singleOrNull { it.id == addressId } ?: notFound()
            company.addresses.remove(address)
            audit.change(outbox, "CompanyAddress", AuditKind.DELETE, address.id, PartiesAudit.snapshot(address), null)
            if (address.isPrimary && company.addresses.isNotEmpty()) {
                // The removal is saved first: the promoted address takes the flag only when the old row is gone.
                store.save(company)
                store.flush()
                company.addresses
                    .sortedWith(compareBy({ it.createdAt }, { it.id }))
                    .first()
                    .isPrimary = true
            }
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    /** Adds a further registration number (PRD C8). Answers with the company; the new number is its last. */
    public fun addNumber(
        id: UUID,
        request: CreateCompanyNumber,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val draft = CompanyNumberDraft.from(request)
            draft.validate()
            val number = CompanyNumber(ids.next(), company.id, clock.instant())
            draft.applyTo(number)
            refuseNumber(company, number)
            company.numbers.add(number)
            audit.change(outbox, "CompanyNumber", AuditKind.CREATE, number.id, null, PartiesAudit.snapshot(number))
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    /** Changes a further number with a JSON Merge Patch (PRD C8). */
    public fun updateNumber(
        id: UUID,
        numberId: UUID,
        body: Any?,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val number = company.numbers.singleOrNull { it.id == numberId } ?: notFound()
            val patch = MergePatch.read(body, CompanyNumberDraft.PATCH_NAMES)
            patch.throwIfInvalid()
            val draft = CompanyNumberDraft.from(number, patch)
            draft.validate()
            // The checks run on a copy, so a refused change leaves the number as it was.
            val candidate = CompanyNumber(number.id, company.id, number.createdAt)
            draft.applyTo(candidate)
            if ((candidate.uniqueScope to candidate.valueKey) != (number.uniqueScope to number.valueKey)) {
                refuseNumber(company, candidate)
            }
            val before = PartiesAudit.snapshot(number)
            draft.applyTo(number)
            audit.change(outbox, "CompanyNumber", AuditKind.UPDATE, number.id, before, PartiesAudit.snapshot(number))
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    /** Removes a further number (PRD C8). */
    public fun removeNumber(
        id: UUID,
        numberId: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        PartiesTransactions.run(unit) { outbox ->
            val company = load(id, precondition)
            val number = company.numbers.singleOrNull { it.id == numberId } ?: notFound()
            company.numbers.remove(number)
            audit.change(outbox, "CompanyNumber", AuditKind.DELETE, number.id, PartiesAudit.snapshot(number), null)
            touch(outbox, company, PartiesAudit.snapshot(company))
            company
        }

    // C8: one number of a type and country per company, and a type, country and value once per tenant (not for "other"); a
    // vat number is compared with every tax number (C6).
    private fun refuseNumber(
        company: Company,
        number: CompanyNumber,
    ) {
        val scope = number.uniqueScope ?: return
        if (company.numbers.any { it.id != number.id && it.uniqueScope == scope }) {
            Refusals.refuse("Parties.Company.NumberTypeExists", "type")
        }
        var code = "Parties.Company.NumberExists"
        var holder = store.findByNumber(scope, number.valueKey, number.id)
        if (number.type == CompanyNumberTypes.VAT) {
            holder = holder ?: store.findByVatKey(number.valueKey, company.id)
            if (holder == null) {
                code = "Parties.Company.TaxNumberExists"
                holder = store.findByTaxKey(number.valueKey, company.id)
            }
        }
        holder?.let { throw ValidationException(listOf(Refusals.duplicate(code, "value", it))) }
    }

    public fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
    ): Page<Company> = store.list(limit, after, includeDeactivated, duplicateTaxNumber)

    public fun count(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
    ): Long = store.count(includeDeactivated, duplicateTaxNumber)

    public fun searchCompanies(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean = false,
    ): List<Company> =
        if (text.isBlank()) emptyList() else store.search(text, limit, includeDeactivated, duplicateTaxNumber)

    override fun get(id: UUID): CompanyInfo? = store.find(id)?.let(::info)

    override fun getMany(ids: Collection<UUID>): List<CompanyInfo> {
        require(ids.size <= CompanyLookup.MAX_ITEMS) { "At most ${CompanyLookup.MAX_ITEMS} ids." }
        return store.findMany(ids).map(::info)
    }

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<CompanyInfo> {
        require(limit in 1..CompanyLookup.MAX_ITEMS) { "The limit is 1 to ${CompanyLookup.MAX_ITEMS}." }
        return searchCompanies(text, limit, includeDeactivated).map(::info)
    }

    private fun load(
        id: UUID,
        precondition: (Company) -> Unit,
    ): Company =
        getRequired(id).also(precondition).also {
            // An erased company is a placeholder: nothing is written back onto it.
            if (it.isErased) Refusals.refuse("Parties.Company.Erased", "status")
        }

    // PRD C4, C7: the caller may read people; the person exists, is active and is not erased, and no other company is
    // linked to them.
    private fun checkPersonLink(
        company: Company,
        personId: UUID,
    ) {
        linkGuard.require()
        val person = people.find(personId)
        if (person == null || person.isErased) Refusals.refuse("Parties.Company.PersonNotFound", "personId")
        if (!person.isActive) Refusals.refuse("Parties.Company.PersonNotActive", "personId")
        store.findByPerson(personId, company.id)?.let {
            throw ValidationException(listOf(Refusals.duplicate("Parties.Company.PersonAlreadyLinked", "personId", it)))
        }
    }

    // C3 (the number as written, per country) and, when asked, C6 (the comparison form, across countries): one item for the
    // tax number.
    private fun refuseDuplicates(
        company: Company,
        checkTaxKey: Boolean,
    ) {
        val items = mutableListOf<ValidationItem>()
        val country = company.country
        if (country != null) {
            company.registrationNumber?.let { number ->
                store.findByRegistrationNumber(country, number, company.id)?.let {
                    items += Refusals.duplicate("Parties.Company.RegistrationNumberExists", "registrationNumber", it)
                }
            }
        }
        val key = company.taxKey.takeIf { checkTaxKey }
        val holder =
            key?.let { store.findByTaxKey(it, company.id) }
                ?: country?.let { c -> company.taxNumber?.let { store.findByTaxNumber(c, it, company.id) } }
                ?: key?.let { store.findByVatKey(it, company.id) }
        holder?.let { items += Refusals.duplicate("Parties.Company.TaxNumberExists", "taxNumber", it) }
        if (items.isNotEmpty()) throw ValidationException(items)
    }

    // The unique index on the primary flag is checked per statement: the old primary is saved as "not primary" before another
    // address takes the flag.
    private fun clearPrimary(
        company: Company,
        needed: Boolean,
    ) {
        val current = company.primaryAddress
        if (needed && current != null) {
            current.isPrimary = false
            store.save(company)
            store.flush()
        }
    }

    private fun touch(
        outbox: Outbox,
        company: Company,
        before: tools.jackson.databind.node.ObjectNode,
        type: String = UPDATED,
    ) {
        company.updatedAt = clock.instant()
        company.version = newVersion()
        store.save(company)
        publish(outbox, type, company)
        audit.change(
            outbox,
            "Company",
            AuditKind.UPDATE,
            company.id,
            before,
            PartiesAudit.snapshot(company),
        )
    }

    private fun publish(
        outbox: Outbox,
        type: String,
        company: Company,
    ) {
        outbox.publish(type, CompanyEventData(company.id, company.kind), company.id.toString())
    }

    public companion object {
        public const val CREATED: String = "parties.company.created"
        public const val UPDATED: String = "parties.company.updated"
        public const val DEACTIVATED: String = "parties.company.deactivated"
        public const val REACTIVATED: String = "parties.company.reactivated"

        /** What other modules see of a company. */
        public fun info(company: Company): CompanyInfo {
            val addresses =
                company.addresses.sortedWith(compareBy({ it.createdAt }, { it.id })).map {
                    AddressInfo(it.id, it.type, it.line1, it.line2, it.city, it.postalCode, it.region, it.country, it.isPrimary)
                }
            return CompanyInfo(
                company.id,
                company.name,
                company.kind,
                company.registrationNumber,
                company.taxNumber,
                company.country,
                company.email,
                company.language,
                company.status,
                company.isErased,
                addresses.firstOrNull { it.isPrimary },
                addresses.filterNot { it.isPrimary },
                company.numbers.sortedWith(compareBy({ it.createdAt }, { it.id })).map {
                    CompanyNumberInfo(it.id, it.type, it.value, it.country, it.label)
                },
            )
        }
    }
}
