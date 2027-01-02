package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.loading.LoadScope
import com.eolentislabs.eolent.kernel.outbox.Outbox
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.parties.domain.AddressTypes
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyKinds
import com.eolentislabs.eolent.parties.domain.LegacyEntityTypes
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.PartyStatuses
import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.RelationshipName
import java.time.Clock
import java.util.Locale
import java.util.UUID

/** How a writer says that a record breaks a rule and is written all the same: the code and the field. */
public typealias LoadMarker = (code: String, field: String) -> Unit

/**
 * The loading operations of the module (hub spec/load.md section 5): they write the records of an old system as they are. A
 * rule that the database does not enforce is marked instead of refused; a value that cannot be stored is refused; a legacy
 * identifier that was erased stays erased. They run only inside a load, so no event leaves the process and no HTTP route
 * reaches them.
 */
@Suppress("LongParameterList", "TooManyFunctions")
public class PartiesLoading(
    private val companies: CompanyStore,
    private val people: PersonStore,
    private val names: RelationshipNameStore,
    private val memberships: MembershipStore,
    private val nameService: RelationshipNameService,
    private val erasure: ErasureStore,
    private val hasher: LegacyKeyHasher,
    private val legacy: LegacyStore,
    private val ids: IdGenerator,
    private val unit: UnitOfWork,
    private val clock: Clock,
) {
    private val uniqueness = CompanyUniqueness(companies)

    public fun createCompany(
        request: LoadCompany,
        legacyId: String,
        mark: LoadMarker,
    ): UUID =
        loading {
            checkLegacyId(LegacyEntityTypes.COMPANY, legacyId)
            // The id of the record is the first one asked for.
            val id = ids.next()
            val now = clock.instant()
            val company = Company(id, request.createdAt ?: now)
            company.updatedAt = now
            company.legacyId = legacyId
            company.version = newVersion()
            val address = applyCompany(company, request, mark)
            if (address != null) {
                val added = CompanyAddress(ids.next(), id, company.createdAt)
                address.applyTo(added)
                added.isPrimary = true
                company.addresses.add(added)
            }
            companies.add(company)
            id
        }

    /**
     * Changes a loaded company to what the old row says now. The address is left as it is: it is a record of its own after
     * the first load.
     */
    public fun updateCompany(
        id: UUID,
        request: LoadCompany,
        mark: LoadMarker,
    ) {
        loading {
            val company = companies.find(id) ?: notFound()
            if (company.isErased) Refusals.refuse("Parties.Company.Erased", "status")
            applyCompany(company, request, mark)
            company.updatedAt = clock.instant()
            company.version = newVersion()
            companies.save(company)
        }
    }

    public fun createAddress(request: LoadAddress): UUID =
        loading {
            val id = ids.next()
            val company = request.companyId?.let(companies::find) ?: Refusals.refuse("Parties.Membership.CompanyNotFound", "companyId")
            if (company.isErased) Refusals.refuse("Parties.Company.Erased", "companyId")
            val draft =
                AddressDraft(
                    request.type ?: AddressTypes.OTHER,
                    request.line1,
                    request.line2,
                    request.city,
                    request.postalCode,
                    request.region,
                    request.country,
                )
            draft.validate()
            val now = clock.instant()
            val address = CompanyAddress(id, company.id, request.createdAt ?: now)
            draft.applyTo(address)
            val primary = request.isPrimary == true
            val current = company.primaryAddress
            if (primary && current != null) {
                current.isPrimary = false
                // Two statements in this order: a unique index allows one primary address at a time.
                companies.save(company)
                companies.flush()
            }
            address.isPrimary = primary || company.addresses.isEmpty()
            company.addresses.add(address)
            company.updatedAt = now
            company.version = newVersion()
            companies.save(company)
            id
        }

    /** Loads a person. A namesake is marked, not refused. */
    public fun createPerson(
        request: LoadPerson,
        legacyId: String,
        mark: LoadMarker,
    ): UUID =
        loading {
            checkLegacyId(LegacyEntityTypes.PERSON, legacyId)
            val now = clock.instant()
            val person = Person(ids.next(), request.createdAt ?: now)
            person.updatedAt = now
            person.legacyId = legacyId
            person.version = newVersion()
            applyPerson(person, request, mark)
            people.add(person)
            person.id
        }

    public fun updatePerson(
        id: UUID,
        request: LoadPerson,
        mark: LoadMarker,
    ) {
        loading {
            val person = people.find(id) ?: notFound()
            if (person.isErased) Refusals.refuse("Parties.Person.Erased", "status")
            applyPerson(person, request, mark)
            person.updatedAt = clock.instant()
            person.version = newVersion()
            people.save(person)
        }
    }

    /** Loads a relationship name that the tenant does not have. */
    public fun createRelationshipName(
        request: LoadRelationshipName,
        legacyId: String,
    ): UUID =
        loading { outbox ->
            checkLegacyId(LegacyEntityTypes.RELATIONSHIP_NAME, legacyId)
            // The id of the record is the first one asked for: the starting set of a new tenant takes its ids after it.
            val id = ids.next()
            nameService.ensureStartingSet(outbox)
            val text = request.text?.let { mapOf((request.language ?: "en") to it) }
            val create = CreateRelationshipName(request.code?.trim(), text)
            create.validate()
            val code = create.code!!
            if (names.findByCode(code) != null) Refusals.refuse("Parties.RelationshipName.CodeExists", "code")
            val now = clock.instant()
            val name = RelationshipName(id, request.createdAt ?: now)
            name.updatedAt = now
            name.code = code
            name.isActive = request.deactivated != true
            name.legacyId = legacyId
            name.version = newVersion()
            for ((language, value) in create.texts!!) name.texts[language.trim().lowercase(Locale.ROOT)] = value.trim()
            names.add(name)
            id
        }

    /** Loads a membership; an old state that the module would not accept today is marked. */
    public fun createMembership(
        request: LoadMembership,
        legacyId: String,
        mark: LoadMarker,
    ): UUID =
        loading { outbox ->
            checkLegacyId(LegacyEntityTypes.MEMBERSHIP, legacyId)
            val id = ids.next()
            nameService.ensureStartingSet(outbox)
            val now = clock.instant()
            val membership = membershipOf(id, request.createdAt ?: now, request, mark)
            membership.updatedAt = now
            membership.legacyId = legacyId
            memberships.add(membership)
            id
        }

    /** Changes a loaded membership to what the old row says now; also how a manager is set in the second pass of a load. */
    public fun updateMembership(
        id: UUID,
        request: LoadMembership,
        mark: LoadMarker,
    ) {
        loading {
            val stored = memberships.find(id) ?: notFound()
            val membership = membershipOf(id, stored.createdAt, request, mark)
            membership.legacyId = stored.legacyId
            membership.updatedAt = clock.instant()
            memberships.save(membership)
        }
    }

    private fun <T> loading(work: (Outbox) -> T): T {
        check(LoadScope.isActive) { "A loading operation runs only inside a load (hub spec/load.md section 2)." }
        return unit.run(work)
    }

    private fun checkLegacyId(
        entityType: String,
        legacyId: String,
    ) {
        require(legacyId.isNotBlank()) { "A loaded record has a legacy identifier." }
        if (legacyId.length > LEGACY_ID) Refusals.refuse(PlatformErrors.Items.TOO_LONG.value, "legacyId")
        if (erasure.hasTombstone(entityType, hasher.hash(entityType, legacyId))) Refusals.refuse("Parties.Legacy.Erased", "legacyId")
        if (legacy.find(entityType, legacyId) != null) Refusals.refuse("Parties.Legacy.InUse", "legacyId")
    }

    // Writes the request into [company] and returns its address, checked, for a create.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun applyCompany(
        company: Company,
        request: LoadCompany,
        mark: LoadMarker,
    ): AddressDraft? {
        val address = addressOf(request)
        val draft =
            CompanyDraft(
                request.name,
                request.kind ?: CompanyKinds.LEGAL_ENTITY,
                request.registrationNumber,
                request.taxNumber,
                request.country,
                request.email,
                request.phone,
                request.language,
                request.note,
                request.personId?.toString(),
                request.tradeName,
                request.taxRegime,
                request.stateRegistration,
            )
        // What is doubtful but can be stored is taken out of the copy that the ordinary rules judge, and marked.
        val doubtful = mutableListOf<Pair<String, String>>()
        val judged =
            CompanyDraft(
                draft.name,
                draft.kind,
                draft.registrationNumber,
                draft.taxNumber,
                draft.country,
                draft.email,
                draft.phone,
                draft.language,
                draft.note,
                draft.personId,
                draft.tradeName,
                draft.taxRegime,
                draft.stateRegistration,
            )
        if (draft.email?.contains('@') == false) {
            judged.email = null
            doubtful += PlatformErrors.Items.INVALID.value to "email"
        }
        if (draft.personId != null && draft.kind != CompanyKinds.NATURAL_PERSON) {
            judged.personId = null
            doubtful += PlatformErrors.Items.INVALID.value to "personId"
        }
        val numbered = (PartyText.number(draft.registrationNumber) ?: PartyText.number(draft.taxNumber)) != null
        if (draft.country.isNullOrBlank() && numbered) {
            // Only the rule that asks for the country: a stand-in lets the other rules judge the rest.
            judged.country = "ZZ"
            doubtful += PlatformErrors.Items.REQUIRED.value to "country"
        }
        judged.validate()
        draft.applyTo(company)
        company.status = if (request.deactivated == true) PartyStatuses.DEACTIVATED else PartyStatuses.ACTIVE

        // The exact numbers of another company of the country are refused (C3).
        uniqueness.refuseCompany(company, false)
        company.taxClaim = company.taxKey
        val key = company.taxKey
        if (key != null && (companies.findByTaxKey(key, company.id) ?: companies.findByVatKey(key, company.id)) != null) {
            // The same number written another way: both companies stay, one of them does not claim it.
            company.taxClaim = null
            doubtful += "Parties.Company.TaxNumberExists" to "taxNumber"
        }
        company.personId?.let { linked ->
            val person = people.find(linked)
            if (person == null || person.isErased) Refusals.refuse("Parties.Company.PersonNotFound", "personId")
            if (companies.findByPerson(linked, company.id) != null) Refusals.refuse("Parties.Company.PersonAlreadyLinked", "personId")
            if (!person.isActive) doubtful += "Parties.Company.PersonNotActive" to "personId"
        }
        doubtful.forEach { (code, field) -> mark(code, field) }
        return address
    }

    // A country alone, as one column often serves the company and its address, is no address.
    private fun addressOf(request: LoadCompany): AddressDraft? {
        val parts =
            listOf(request.addressLine1, request.addressLine2, request.addressCity, request.addressPostalCode, request.addressRegion)
        if (parts.all { it.isNullOrBlank() }) return null
        val v = Violations()
        if (v.required("addressLine1", request.addressLine1)) v.tooLong("addressLine1", request.addressLine1, AddressDraft.LINE)
        v.tooLong("addressLine2", request.addressLine2, AddressDraft.LINE)
        if (v.required("addressCity", request.addressCity)) v.tooLong("addressCity", request.addressCity, AddressDraft.CITY)
        v.tooLong("addressPostalCode", request.addressPostalCode, AddressDraft.POSTAL_CODE)
        v.tooLong("addressRegion", request.addressRegion, AddressDraft.CITY)
        if (v.required("addressCountry", request.addressCountry)) {
            v.check("addressCountry", request.addressCountry!!.trim().let { it.length == 2 && it.all(Char::isLetter) })
        }
        v.throwIfAny()
        return AddressDraft(
            AddressTypes.REGISTERED_OFFICE,
            request.addressLine1,
            request.addressLine2,
            request.addressCity,
            request.addressPostalCode,
            request.addressRegion,
            request.addressCountry,
        )
    }

    private fun applyPerson(
        person: Person,
        request: LoadPerson,
        mark: LoadMarker,
    ) {
        val draft =
            PersonDraft(
                request.firstName,
                request.lastName,
                request.title,
                request.email,
                request.phone,
                request.language,
                request.note,
            )
        val doubtful = draft.email?.contains('@') == false
        PersonDraft(
            draft.firstName,
            draft.lastName,
            draft.title,
            draft.email.takeUnless { doubtful },
            draft.phone,
            draft.language,
            draft.note,
        ).validate()
        draft.applyTo(person)
        person.status = if (request.deactivated == true) PartyStatuses.DEACTIVATED else PartyStatuses.ACTIVE
        val email = person.email
        if (email != null && people.findByEmail(email, person.id) != null) Refusals.refuse("Parties.Person.EmailExists", "email")
        if (doubtful) mark(PlatformErrors.Items.INVALID.value, "email")
        if (people.findNamesakes(person.nameKey, person.id).isNotEmpty()) mark("Parties.Person.NameExists", "lastName")
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private fun membershipOf(
        id: UUID,
        createdAt: java.time.Instant,
        request: LoadMembership,
        mark: LoadMarker,
    ): Membership {
        val nameId = request.relationshipNameId ?: request.relationshipCode?.let { names.findByCode(it.trim()) }
        val name = nameId?.let(names::find) ?: Refusals.refuse("Parties.Membership.RelationshipNameNotFound", "relationshipNameId")
        val create =
            CreateMembership(
                request.companyId,
                request.personId,
                name.id,
                request.validFrom,
                request.position,
                request.validTo,
                request.reportsToMembershipId,
            )
        create.validate()
        val company = companies.find(create.companyId!!) ?: Refusals.refuse("Parties.Membership.CompanyNotFound", "companyId")
        val person = people.find(create.personId!!) ?: Refusals.refuse("Parties.Membership.PersonNotFound", "personId")
        val position = PartyText.clean(request.position)
        if (person.isErased && position != null) Refusals.refuse("Parties.Person.Erased", "position")
        val membership = Membership(id, company.id, person.id, name.id, createdAt)
        membership.position = position
        membership.validFrom = create.validFrom!!
        membership.validTo = create.validTo
        membership.version = newVersion()
        if (!company.isActive) mark("Parties.Membership.CompanyNotActive", "companyId")
        if (!person.isActive) mark("Parties.Membership.PersonNotActive", "personId")
        if (!name.isActive) mark("Parties.Membership.RelationshipNameNotActive", "relationshipNameId")
        if (memberships.findOverlapping(company.id, person.id, name.id, membership.validFrom, membership.validTo, id) != null) {
            mark("Parties.Membership.Overlaps", "validFrom")
        } else {
            val namesakes =
                memberships.findNamesakeOverlaps(
                    company.id,
                    name.id,
                    person.nameKey,
                    person.id,
                    membership.validFrom,
                    membership.validTo,
                    id,
                )
            val distinct = people.distinctIds(person.id)
            if (namesakes.any { it.personId !in distinct }) mark("Parties.Membership.NamesakeHoldsTheRole", "personId")
        }
        request.reportsToMembershipId?.let { checkManager(membership, it, mark) }
        membership.reportsToMembershipId = request.reportsToMembershipId
        return membership
    }

    // A manager that is not there, or that is the membership itself, cannot be stored; the other rules are marked.
    private fun checkManager(
        membership: Membership,
        manager: UUID,
        mark: LoadMarker,
    ) {
        val all = memberships.listForCompany(membership.companyId).associateBy { it.id }
        if (manager == membership.id || manager !in all) {
            if (manager == membership.id || memberships.find(manager) == null) {
                Refusals.refuse("Parties.Membership.ManagerNotInCompany", "reportsToMembershipId")
            }
            mark("Parties.Membership.ManagerNotInCompany", "reportsToMembershipId")
            return
        }
        val seen = mutableSetOf<UUID>()
        var up: UUID? = manager
        while (up != null && seen.add(up)) {
            if (up == membership.id) {
                mark("Parties.Membership.ReportsToItsSubordinate", "reportsToMembershipId")
                return
            }
            up = all[up]?.reportsToMembershipId
        }
    }

    public companion object {
        /** The rules a company may be loaded against. */
        public val COMPANY_MARKS: List<String> =
            listOf(
                "Parties.Company.TaxNumberExists",
                "Parties.Company.PersonNotActive",
                "Eolent.Validation.Invalid",
                "Eolent.Validation.Required",
            )

        /** The rules a person may be loaded against. */
        public val PERSON_MARKS: List<String> = listOf("Parties.Person.NameExists", "Eolent.Validation.Invalid")

        /** The rules a membership may be loaded against. */
        public val MEMBERSHIP_MARKS: List<String> =
            listOf(
                "Parties.Membership.CompanyNotActive",
                "Parties.Membership.PersonNotActive",
                "Parties.Membership.RelationshipNameNotActive",
                "Parties.Membership.Overlaps",
                "Parties.Membership.NamesakeHoldsTheRole",
                "Parties.Membership.ManagerNotInCompany",
                "Parties.Membership.ReportsToItsSubordinate",
            )

        private const val LEGACY_ID = 100
    }
}
