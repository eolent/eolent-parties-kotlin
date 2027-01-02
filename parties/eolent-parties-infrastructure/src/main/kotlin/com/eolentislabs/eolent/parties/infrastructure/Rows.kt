package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.data.TenantScopedEntity
import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Id
import jakarta.persistence.IdClass
import jakarta.persistence.Table
import jakarta.persistence.Version
import java.io.Serializable
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

// The rows of the module's tables. Tenant-scoped (Hibernate adds the tenant to every statement) and open, like every member
// of an entity, so that Hibernate can make lazy proxies. No associations: a row names another by its id and the stores
// load what a use case needs, so no statement is a surprise.

@Entity
@Table(name = "parties_company")
internal open class CompanyRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(nullable = false, length = 20) open var kind: String = "",
    @field:Column(nullable = false, length = 255) open var name: String = "",
    @field:Column(name = "registration_number", length = 50) open var registrationNumber: String? = null,
    @field:Column(name = "tax_number", length = 50) open var taxNumber: String? = null,
    @field:Column(length = 2) open var country: String? = null,
    @field:Column(length = 320) open var email: String? = null,
    @field:Column(length = 50) open var phone: String? = null,
    @field:Column(length = 10) open var language: String? = null,
    @field:Column(length = 2000) open var note: String? = null,
    @field:Column(name = "person_id") open var personId: UUID? = null,
    @field:Column(name = "trade_name", length = 255) open var tradeName: String? = null,
    @field:Column(name = "tax_regime", length = 50) open var taxRegime: String? = null,
    @field:Column(name = "state_registration", length = 50) open var stateRegistration: String? = null,
    @field:Column(nullable = false, length = 20) open var status: String = "",
    @field:Column(name = "erased_at") open var erasedAt: Instant? = null,
    @field:Column(name = "legacy_id", length = 100) open var legacyId: String? = null,
    @field:Column(nullable = false, length = 64) open var etag: String = "",
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
    @field:Column(name = "updated_at", nullable = false) open var updatedAt: Instant = Instant.EPOCH,
    @field:Column(name = "tax_key", length = 52) open var taxKey: String? = null,
    @field:Column(name = "tax_claim", length = 52) open var taxClaim: String? = null,
) : TenantScopedEntity() {
    @field:Version
    @field:Column(name = "lock_version", nullable = false)
    open var lockVersion: Long = 0
}

@Entity
@Table(name = "parties_company_number")
internal open class NumberRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(name = "company_id", nullable = false) open var companyId: UUID = UUID(0, 0),
    @field:Column(nullable = false, length = 20) open var type: String = "",
    @field:Column(name = "value", nullable = false, length = 50) open var number: String = "",
    @field:Column(name = "value_key", nullable = false, length = 52) open var valueKey: String = "",
    @field:Column(length = 2) open var country: String? = null,
    @field:Column(length = 100) open var label: String? = null,
    @field:Column(name = "unique_scope", length = 23) open var uniqueScope: String? = null,
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
) : TenantScopedEntity()

@Entity
@Table(name = "parties_company_address")
internal open class AddressRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(name = "company_id", nullable = false) open var companyId: UUID = UUID(0, 0),
    @field:Column(nullable = false, length = 20) open var type: String = "",
    @field:Column(nullable = false, length = 255) open var line1: String = "",
    @field:Column(length = 255) open var line2: String? = null,
    @field:Column(nullable = false, length = 100) open var city: String = "",
    @field:Column(name = "postal_code", length = 20) open var postalCode: String? = null,
    @field:Column(length = 100) open var region: String? = null,
    @field:Column(nullable = false, length = 2) open var country: String = "",
    @field:Column(name = "is_primary", nullable = false) open var isPrimary: Boolean = false,
    // true for the primary address and null for every other: a unique index over the company and this column allows at most one.
    @field:Column(name = "primary_marker") open var primaryMarker: Boolean? = null,
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
) : TenantScopedEntity()

@Entity
@Table(name = "parties_person")
internal open class PersonRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(name = "first_name", nullable = false, length = 100) open var firstName: String = "",
    @field:Column(name = "last_name", nullable = false, length = 100) open var lastName: String = "",
    @field:Column(length = 50) open var title: String? = null,
    @field:Column(length = 320) open var email: String? = null,
    @field:Column(length = 50) open var phone: String? = null,
    @field:Column(length = 10) open var language: String? = null,
    @field:Column(length = 2000) open var note: String? = null,
    @field:Column(name = "name_key", nullable = false, length = 255) open var nameKey: String = "",
    @field:Column(nullable = false, length = 20) open var status: String = "",
    @field:Column(name = "erased_at") open var erasedAt: Instant? = null,
    @field:Column(name = "legacy_id", length = 100) open var legacyId: String? = null,
    @field:Column(nullable = false, length = 64) open var etag: String = "",
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
    @field:Column(name = "updated_at", nullable = false) open var updatedAt: Instant = Instant.EPOCH,
) : TenantScopedEntity() {
    @field:Version
    @field:Column(name = "lock_version", nullable = false)
    open var lockVersion: Long = 0
}

internal data class PairKey(
    var personAId: UUID = UUID(0, 0),
    var personBId: UUID = UUID(0, 0),
) : Serializable {
    private companion object {
        const val serialVersionUID: Long = 1L
    }
}

@Entity
@Table(name = "parties_person_distinct_pair")
@IdClass(PairKey::class)
internal open class DistinctPairRow(
    @field:Id @field:Column(name = "person_a_id") open var personAId: UUID = UUID(0, 0),
    @field:Id @field:Column(name = "person_b_id") open var personBId: UUID = UUID(0, 0),
    @field:Column(name = "confirmed_by", nullable = false) open var confirmedBy: UUID = UUID(0, 0),
    @field:Column(name = "confirmed_at", nullable = false) open var confirmedAt: Instant = Instant.EPOCH,
) : TenantScopedEntity()

@Entity
@Table(name = "parties_relationship_name")
internal open class RelationshipNameRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(nullable = false, length = 50) open var code: String = "",
    @field:Column(name = "is_active", nullable = false) open var isActive: Boolean = true,
    @field:Column(name = "legacy_id", length = 100) open var legacyId: String? = null,
    @field:Column(nullable = false, length = 64) open var etag: String = "",
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
    @field:Column(name = "updated_at", nullable = false) open var updatedAt: Instant = Instant.EPOCH,
) : TenantScopedEntity() {
    @field:Version
    @field:Column(name = "lock_version", nullable = false)
    open var lockVersion: Long = 0
}

internal data class TextKey(
    var relationshipNameId: UUID = UUID(0, 0),
    var language: String = "",
) : Serializable {
    private companion object {
        const val serialVersionUID: Long = 1L
    }
}

@Entity
@Table(name = "parties_relationship_name_text")
@IdClass(TextKey::class)
internal open class NameTextRow(
    @field:Id @field:Column(name = "relationship_name_id") open var relationshipNameId: UUID = UUID(0, 0),
    @field:Id @field:Column(length = 10) open var language: String = "",
    @field:Column(nullable = false, length = 100) open var text: String = "",
) : TenantScopedEntity()

@Entity
@Table(name = "parties_membership")
internal open class MembershipRow(
    @field:Id open var id: UUID = UUID(0, 0),
    @field:Column(name = "company_id", nullable = false) open var companyId: UUID = UUID(0, 0),
    @field:Column(name = "person_id", nullable = false) open var personId: UUID = UUID(0, 0),
    @field:Column(name = "relationship_name_id", nullable = false) open var relationshipNameId: UUID = UUID(0, 0),
    @field:Column(length = 100) open var position: String? = null,
    @field:Column(name = "valid_from", nullable = false) open var validFrom: LocalDate = LocalDate.EPOCH,
    @field:Column(name = "valid_to") open var validTo: LocalDate? = null,
    @field:Column(name = "reports_to_membership_id") open var reportsToMembershipId: UUID? = null,
    @field:Column(name = "legacy_id", length = 100) open var legacyId: String? = null,
    @field:Column(nullable = false, length = 64) open var etag: String = "",
    @field:Column(name = "created_at", nullable = false) open var createdAt: Instant = Instant.EPOCH,
    @field:Column(name = "updated_at", nullable = false) open var updatedAt: Instant = Instant.EPOCH,
) : TenantScopedEntity() {
    @field:Version
    @field:Column(name = "lock_version", nullable = false)
    open var lockVersion: Long = 0
}

internal data class TombstoneKey(
    var entityType: String = "",
    var keyHash: String = "",
) : Serializable {
    private companion object {
        const val serialVersionUID: Long = 1L
    }
}

@Entity
@Table(name = "parties_legacy_tombstone")
@IdClass(TombstoneKey::class)
internal open class TombstoneRow(
    @field:Id @field:Column(name = "entity_type", length = 20) open var entityType: String = "",
    @field:Id @field:Column(name = "key_hash", length = 100) open var keyHash: String = "",
    @field:Column(name = "erased_at", nullable = false) open var erasedAt: Instant = Instant.EPOCH,
) : TenantScopedEntity()
