package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.data.EolentUnitOfWorkAutoConfiguration
import com.eolentislabs.eolent.data.ModuleSchema
import com.eolentislabs.eolent.kernel.access.AccessEvaluator
import com.eolentislabs.eolent.kernel.access.PermissionName
import com.eolentislabs.eolent.kernel.audit.AuditTrail
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.PlatformException
import com.eolentislabs.eolent.kernel.ids.IdGenerator
import com.eolentislabs.eolent.kernel.loading.LoadErasure
import com.eolentislabs.eolent.kernel.persistence.UnitOfWork
import com.eolentislabs.eolent.kernel.tenancy.TenantContext
import com.eolentislabs.eolent.parties.application.CompanyImportRows
import com.eolentislabs.eolent.parties.application.CompanyService
import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.parties.application.DistinctConfirmer
import com.eolentislabs.eolent.parties.application.ErasureService
import com.eolentislabs.eolent.parties.application.LegacyKeyHasher
import com.eolentislabs.eolent.parties.application.MembershipService
import com.eolentislabs.eolent.parties.application.MigrationGuard
import com.eolentislabs.eolent.parties.application.MigrationService
import com.eolentislabs.eolent.parties.application.PartyWriterService
import com.eolentislabs.eolent.parties.application.PersonImportRows
import com.eolentislabs.eolent.parties.application.PersonLinkGuard
import com.eolentislabs.eolent.parties.application.PersonService
import com.eolentislabs.eolent.parties.application.RelationshipNameService
import com.eolentislabs.eolent.parties.contracts.CompanyLookup
import com.eolentislabs.eolent.parties.contracts.MembershipLookup
import com.eolentislabs.eolent.parties.contracts.PartiesMigration
import com.eolentislabs.eolent.parties.contracts.PartyWriter
import com.eolentislabs.eolent.parties.contracts.PersonLookup
import com.eolentislabs.eolent.parties.infrastructure.HmacLegacyKeyHasher
import com.eolentislabs.eolent.parties.infrastructure.PartiesStores
import com.eolentislabs.eolent.web.api.ImportAction
import jakarta.persistence.EntityManager
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.support.BeanDefinitionRegistry
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.AutoConfigurationPackages
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.ImportBeanDefinitionRegistrar
import org.springframework.core.type.AnnotationMetadata
import java.time.Clock

/** Settings of the Parties module (`eolent.parties.*`). */
@ConfigurationProperties("eolent.parties")
public data class PartiesProperties(
    /**
     * The secret of the keyed hash an erased record leaves of its legacy identifier: at least 16 characters, kept the
     * same for the life of the installation. Needed only when a record that has a legacy identifier is erased.
     */
    val tombstoneSecret: String? = null,
)

/** Lets Hibernate find the module's rows next to the application's own entities. */
internal class PartiesEntityPackages : ImportBeanDefinitionRegistrar {
    override fun registerBeanDefinitions(
        importingClassMetadata: AnnotationMetadata,
        registry: BeanDefinitionRegistry,
    ) {
        AutoConfigurationPackages.register(registry, "com.eolentislabs.eolent.parties.infrastructure")
    }
}

/**
 * The Parties module: its tables (`db/eolent-modules/parties`), the stores, the use cases, the lookups other modules use
 * (`CompanyLookup`, `PersonLookup`, `MembershipLookup`, `PartiesMigration`) and the operations.
 */
@AutoConfiguration(after = [EolentUnitOfWorkAutoConfiguration::class])
@EnableConfigurationProperties(PartiesProperties::class)
@Import(
    PartiesEntityPackages::class,
    CompaniesController::class,
    PeopleController::class,
    MembershipsController::class,
    ImportsController::class,
)
public class PartiesAutoConfiguration {
    @Bean
    public fun eolentPartiesSchema(): ModuleSchema = ModuleSchema("parties")

    @Bean
    @ConditionalOnMissingBean
    public fun eolentPartiesStores(em: EntityManager): PartiesStores = PartiesStores(em)

    @Bean
    @ConditionalOnMissingBean
    public fun eolentPartiesLegacyKeyHasher(properties: PartiesProperties): LegacyKeyHasher =
        HmacLegacyKeyHasher(properties.tombstoneSecret)

    /** Who may confirm that namesakes are different humans: a caller that holds `Parties.People.ConfirmDistinct`. */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentPartiesDistinctConfirmer(access: AccessEvaluator): DistinctConfirmer =
        DistinctConfirmer {
            val caller = TenantContext.currentCaller
            caller?.takeIf { access.holds(it, TenantContext.currentTenantId, PermissionName(CONFIRM_DISTINCT)) }?.id
        }

    /** Linking a company to a person needs `Parties.People.Read` (PRD C7). */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentPartiesPersonLinkGuard(access: AccessEvaluator): PersonLinkGuard =
        PersonLinkGuard {
            val caller = TenantContext.currentCaller ?: throw PlatformException(PlatformErrors.UNAUTHENTICATED)
            if (!access.holds(caller, TenantContext.currentTenantId, PermissionName(READ_PEOPLE))) {
                throw PlatformException(PlatformErrors.FORBIDDEN)
            }
        }

    /** Migration calls need the host permission `Parties.Migration.Resolve`. */
    @Bean
    @ConditionalOnMissingBean
    public fun eolentPartiesMigrationGuard(access: AccessEvaluator): MigrationGuard =
        MigrationGuard {
            val caller = TenantContext.currentCaller ?: throw PlatformException(PlatformErrors.UNAUTHENTICATED)
            access.demand(caller, TenantContext.currentTenantId, PermissionName(MIGRATION_RESOLVE))
        }

    @Bean
    @ConditionalOnMissingBean
    public fun eolentRelationshipNameService(
        stores: PartiesStores,
        unit: UnitOfWork,
        ids: IdGenerator,
        clock: ObjectProvider<Clock>,
        audit: ObjectProvider<AuditTrail>,
    ): RelationshipNameService =
        RelationshipNameService(
            stores.relationshipNames,
            unit,
            ids,
            clock.getIfAvailable {
                Clock.systemUTC()
            },
            audit.ifAvailable,
        )

    @Bean
    @ConditionalOnMissingBean
    public fun eolentCompanyService(
        stores: PartiesStores,
        unit: UnitOfWork,
        ids: IdGenerator,
        clock: ObjectProvider<Clock>,
        guard: PersonLinkGuard,
        audit: ObjectProvider<AuditTrail>,
    ): CompanyService =
        CompanyService(
            stores.companies,
            stores.people,
            unit,
            ids,
            clock.getIfAvailable {
                Clock.systemUTC()
            },
            guard,
            audit.ifAvailable,
        )

    @Bean
    @ConditionalOnMissingBean
    public fun eolentPersonService(
        stores: PartiesStores,
        unit: UnitOfWork,
        ids: IdGenerator,
        clock: ObjectProvider<Clock>,
        confirmer: DistinctConfirmer,
        audit: ObjectProvider<AuditTrail>,
    ): PersonService = PersonService(stores.people, unit, ids, clock.getIfAvailable { Clock.systemUTC() }, confirmer, audit.ifAvailable)

    @Bean
    @ConditionalOnMissingBean
    public fun eolentMembershipService(
        stores: PartiesStores,
        names: RelationshipNameService,
        unit: UnitOfWork,
        ids: IdGenerator,
        clock: ObjectProvider<Clock>,
        audit: ObjectProvider<AuditTrail>,
    ): MembershipService =
        MembershipService(
            stores.memberships,
            stores.companies,
            stores.people,
            stores.relationshipNames,
            names,
            unit,
            ids,
            clock.getIfAvailable { Clock.systemUTC() },
            audit.ifAvailable,
        )

    @Bean
    @ConditionalOnMissingBean
    public fun eolentErasureService(
        stores: PartiesStores,
        hasher: LegacyKeyHasher,
        unit: UnitOfWork,
        clock: ObjectProvider<Clock>,
        audit: ObjectProvider<AuditTrail>,
        loads: ObjectProvider<LoadErasure>,
    ): ErasureService =
        ErasureService(
            stores.companies,
            stores.people,
            stores.erasure,
            hasher,
            unit,
            clock.getIfAvailable {
                Clock.systemUTC()
            },
            stores.memberships,
            audit.ifAvailable,
            loads.ifAvailable,
        )

    /** What other modules create parties with (PRD K5 to K7). */
    @Bean
    @ConditionalOnMissingBean(PartyWriter::class)
    public fun eolentPartyWriter(
        people: PersonService,
        companies: CompanyService,
        memberships: MembershipService,
        names: RelationshipNameService,
        stores: PartiesStores,
    ): PartyWriter = PartyWriterService(people, companies, memberships, names, stores.relationshipNames)

    @Bean
    @ConditionalOnMissingBean
    public fun eolentMigrationService(
        stores: PartiesStores,
        hasher: LegacyKeyHasher,
        guard: MigrationGuard,
        unit: UnitOfWork,
    ): MigrationService = MigrationService(stores.legacy, stores.erasure, hasher, guard, unit)

    // What a row of the import is (PRD IM1); the kernel checks each against the manifest at startup.
    @Bean
    public fun eolentPartiesCompanyImport(
        companies: CompanyService,
        stores: PartiesStores,
        access: AccessEvaluator,
    ): ImportAction<CreateCompany> =
        PartiesImports.companies(companies, CompanyImportRows(stores.companies), PersonImportRows(stores.people)) {
            val caller = TenantContext.currentCaller
            caller != null && access.holds(caller, TenantContext.currentTenantId, PermissionName(READ_PEOPLE))
        }

    @Bean
    public fun eolentPartiesPersonImport(
        people: PersonService,
        stores: PartiesStores,
    ): ImportAction<CreatePerson> = PartiesImports.people(people, PersonImportRows(stores.people))

    // The lookups other modules use, by the interfaces of the contracts.
    @Bean
    @ConditionalOnMissingBean(CompanyLookup::class)
    public fun eolentCompanyLookup(service: CompanyService): CompanyLookup = service

    @Bean
    @ConditionalOnMissingBean(PersonLookup::class)
    public fun eolentPersonLookup(service: PersonService): PersonLookup = service

    @Bean
    @ConditionalOnMissingBean(MembershipLookup::class)
    public fun eolentMembershipLookup(service: MembershipService): MembershipLookup = service

    @Bean
    @ConditionalOnMissingBean(PartiesMigration::class)
    public fun eolentPartiesMigration(service: MigrationService): PartiesMigration = service

    private companion object {
        const val READ_PEOPLE = "Parties.People.Read"
        const val CONFIRM_DISTINCT = "Parties.People.ConfirmDistinct"
        const val MIGRATION_RESOLVE = "Parties.Migration.Resolve"
    }
}
