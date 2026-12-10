package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.parties.application.CompanyStore
import com.eolentislabs.eolent.parties.application.ErasureStore
import com.eolentislabs.eolent.parties.application.LegacyKeyHasher
import com.eolentislabs.eolent.parties.application.LegacyStore
import com.eolentislabs.eolent.parties.application.MembershipStore
import com.eolentislabs.eolent.parties.application.PersonStore
import com.eolentislabs.eolent.parties.application.RelationshipNameStore
import jakarta.persistence.EntityManager
import java.nio.charset.StandardCharsets
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The stores of the module on JPA, built over the application's [EntityManager]. Every statement is confined to the current tenant. */
public class PartiesStores(
    em: EntityManager,
) {
    public val companies: CompanyStore = JpaCompanyStore(em)
    public val people: PersonStore = JpaPersonStore(em)
    public val relationshipNames: RelationshipNameStore = JpaRelationshipNameStore(em)
    public val memberships: MembershipStore = JpaMembershipStore(em)
    public val erasure: ErasureStore = JpaErasureStore(em)
    public val legacy: LegacyStore = JpaLegacyStore(em)
}

/**
 * The keyed hash a tombstone keeps of a legacy identifier: an HMAC-SHA256 with an installation secret, never the
 * identifier itself, because legacy keys are often sequential and a plain hash could be reversed by trying them all. The
 * secret (at least 16 characters) is needed only when a record that has a legacy identifier is erased or looked up.
 */
public class HmacLegacyKeyHasher(
    secret: String?,
) : LegacyKeyHasher {
    private val key: ByteArray? = secret?.takeIf { it.isNotEmpty() }?.toByteArray(StandardCharsets.UTF_8)

    override fun hash(
        entityType: String,
        legacyId: String,
    ): String {
        val secret = key
        check(secret != null && secret.size >= MIN_SECRET) {
            "Set eolent.parties.tombstone-secret (at least $MIN_SECRET characters, kept the same for the life of the installation): " +
                "erasing a record that has a legacy identifier keeps a keyed hash of it."
        }
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret, "HmacSHA256"))
        return mac.doFinal("$entityType\n$legacyId".toByteArray(StandardCharsets.UTF_8)).toHexString()
    }

    private companion object {
        const val MIN_SECRET = 16
    }
}
