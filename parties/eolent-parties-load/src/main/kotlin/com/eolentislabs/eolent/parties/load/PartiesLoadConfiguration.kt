package com.eolentislabs.eolent.parties.load

import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.load.LoadRecord
import com.eolentislabs.eolent.load.LoadUniqueRule
import com.eolentislabs.eolent.load.LoadWriter
import com.eolentislabs.eolent.parties.application.LegacyKeyHasher
import com.eolentislabs.eolent.parties.application.LoadAddress
import com.eolentislabs.eolent.parties.application.LoadCompany
import com.eolentislabs.eolent.parties.application.LoadMarker
import com.eolentislabs.eolent.parties.application.LoadMembership
import com.eolentislabs.eolent.parties.application.LoadPerson
import com.eolentislabs.eolent.parties.application.LoadRelationshipName
import com.eolentislabs.eolent.parties.application.PartiesLoading
import com.eolentislabs.eolent.parties.application.RelationshipNameService
import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.infrastructure.PartiesRecordTypes
import com.eolentislabs.eolent.parties.infrastructure.PartiesStores
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import java.time.Clock

private const val MODULE = "parties"

private fun sameNumber(
    field: String,
    code: String,
): LoadUniqueRule = LoadUniqueRule(listOf("country", field), code) { PartyText.number(it).orEmpty() }

private val LoadRecord.marker: LoadMarker get() = { code, field -> mark(code, field) }

/**
 * The writers of `Parties.Company`, `Parties.CompanyAddress`, `Parties.Person`, `Parties.RelationshipName` and
 * `Parties.Membership`: import it in a load program that has the Parties module, never in a web application.
 */
@Configuration(proxyBeanMethods = false)
public class PartiesLoadConfiguration {
    @Bean
    public fun eolentPartiesLoading(
        stores: PartiesStores,
        names: RelationshipNameService,
        hasher: LegacyKeyHasher,
        ids: IdGenerator,
        unit: UnitOfWork,
        clock: ObjectProvider<Clock>,
    ): PartiesLoading =
        PartiesLoading(
            stores.companies,
            stores.people,
            stores.relationshipNames,
            stores.memberships,
            names,
            stores.erasure,
            hasher,
            stores.legacy,
            ids,
            unit,
            clock.getIfAvailable { Clock.systemUTC() },
        )

    @Bean
    public fun eolentPartiesCompanyLoadWriter(loading: PartiesLoading): LoadWriter<LoadCompany> =
        LoadWriter(
            MODULE,
            "Company",
            PartiesRecordTypes.company,
            LoadCompany::class,
            create = { request, record -> loading.createCompany(request, record.legacyId, record.marker) },
            mayMark = PartiesLoading.COMPANY_MARKS,
            update = { request, record -> loading.updateCompany(record.id, request, record.marker) },
            // What a create refuses (PRD C3): the numbers of one country, compared as they are stored.
            unique =
                listOf(
                    sameNumber("registrationNumber", "Parties.Company.RegistrationNumberExists"),
                    sameNumber("taxNumber", "Parties.Company.TaxNumberExists"),
                ),
        )

    @Bean
    public fun eolentPartiesAddressLoadWriter(loading: PartiesLoading): LoadWriter<LoadAddress> =
        LoadWriter(
            MODULE,
            "CompanyAddress",
            PartiesRecordTypes.companyAddress,
            LoadAddress::class,
            create = { request, _ -> loading.createAddress(request) },
        )

    @Bean
    public fun eolentPartiesPersonLoadWriter(loading: PartiesLoading): LoadWriter<LoadPerson> =
        LoadWriter(
            MODULE,
            "Person",
            PartiesRecordTypes.person,
            LoadPerson::class,
            create = { request, record -> loading.createPerson(request, record.legacyId, record.marker) },
            mayMark = PartiesLoading.PERSON_MARKS,
            // The database holds the address as it is stored; rows that differ in case or outer spaces are one.
            unique =
                listOf(
                    LoadUniqueRule(listOf("email"), "Parties.Person.EmailExists") { PartyText.email(it).orEmpty() },
                ),
            update = { request, record -> loading.updatePerson(record.id, request, record.marker) },
        )

    @Bean
    public fun eolentPartiesRelationshipNameLoadWriter(loading: PartiesLoading): LoadWriter<LoadRelationshipName> =
        LoadWriter(
            MODULE,
            "RelationshipName",
            PartiesRecordTypes.relationshipName,
            LoadRelationshipName::class,
            create = { request, record -> loading.createRelationshipName(request, record.legacyId) },
            unique =
                listOf(
                    LoadUniqueRule(listOf("code"), "Parties.RelationshipName.CodeExists") { PartyText.clean(it).orEmpty() },
                ),
        )

    @Bean
    public fun eolentPartiesMembershipLoadWriter(loading: PartiesLoading): LoadWriter<LoadMembership> =
        LoadWriter(
            MODULE,
            "Membership",
            PartiesRecordTypes.membership,
            LoadMembership::class,
            create = { request, record -> loading.createMembership(request, record.legacyId, record.marker) },
            mayMark = PartiesLoading.MEMBERSHIP_MARKS,
            update = { request, record -> loading.updateMembership(record.id, request, record.marker) },
        )
}
