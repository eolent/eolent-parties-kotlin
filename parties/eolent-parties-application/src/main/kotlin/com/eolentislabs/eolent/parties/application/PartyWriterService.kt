package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.parties.contracts.CompanyInfo
import com.eolentislabs.eolent.parties.contracts.MembershipInfo
import com.eolentislabs.eolent.parties.contracts.NewCompany
import com.eolentislabs.eolent.parties.contracts.NewMembership
import com.eolentislabs.eolent.parties.contracts.NewPerson
import com.eolentislabs.eolent.parties.contracts.PartyWriter
import com.eolentislabs.eolent.parties.contracts.PersonInfo
import com.eolentislabs.eolent.parties.domain.Membership
import java.util.UUID

/** Creates parties for other modules (PRD K5, K6): the use cases of the HTTP operations, idempotent by the caller's id. */
public class PartyWriterService(
    private val people: PersonService,
    private val companies: CompanyService,
    private val memberships: MembershipService,
    private val names: RelationshipNameService,
    private val nameStore: RelationshipNameStore,
) : PartyWriter {
    override fun createPerson(
        id: UUID,
        person: NewPerson,
    ): PersonInfo {
        refuseNil(id)
        val request =
            CreatePerson(
                person.firstName,
                person.lastName,
                person.title,
                person.email,
                person.phone,
                person.language,
                person.note,
                person.confirmDistinct,
            )
        return PersonService.info(people.createWithId(id, request))
    }

    override fun createCompany(
        id: UUID,
        company: NewCompany,
    ): CompanyInfo {
        refuseNil(id)
        val request =
            CreateCompany(
                company.name,
                company.kind,
                company.registrationNumber,
                company.taxNumber,
                company.country,
                company.email,
                company.phone,
                company.language,
                company.note,
                company.personId,
                company.tradeName,
                company.taxRegime,
                company.stateRegistration,
            )
        return CompanyService.info(companies.createWithId(id, request))
    }

    override fun createMembership(
        id: UUID,
        membership: NewMembership,
    ): MembershipInfo {
        refuseNil(id)
        // A repeat is a pure read (K6): it never looks at the arguments or seeds anything, and reports the stored code.
        memberships.find(id)?.let { return info(it) }
        // The starting set of names is seeded before the code is looked up (a new tenant has none); seeding is repeatable.
        names.seed()
        val nameId =
            nameStore.findByCode(membership.relationshipCode)
                ?: Refusals.refuse("Parties.Membership.RelationshipNameNotFound", "relationshipCode")
        val request =
            CreateMembership(
                membership.companyId,
                membership.personId,
                nameId,
                membership.validFrom,
                membership.position,
                membership.validTo,
                membership.reportsToMembershipId,
            )
        return info(memberships.createWithId(id, request))
    }

    private fun info(m: Membership) =
        MembershipInfo(
            m.id,
            m.companyId,
            m.personId,
            nameStore.find(m.relationshipNameId)?.code.orEmpty(),
            m.position,
            m.validFrom,
            m.validTo,
            m.reportsToMembershipId,
        )

    private fun refuseNil(id: UUID) {
        if (id == UUID(0, 0)) Refusals.refuse("Parties.Writer.IdRequired", "id")
    }
}
