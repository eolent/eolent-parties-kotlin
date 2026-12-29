package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.kernel.persistence.ConcurrencyConflictException
import com.eolentislabs.eolent.parties.application.CompanyStore
import com.eolentislabs.eolent.parties.application.ErasureStore
import com.eolentislabs.eolent.parties.application.LegacyStore
import com.eolentislabs.eolent.parties.application.ListPosition
import com.eolentislabs.eolent.parties.application.MembershipFilter
import com.eolentislabs.eolent.parties.application.MembershipStore
import com.eolentislabs.eolent.parties.application.Page
import com.eolentislabs.eolent.parties.application.PersonStore
import com.eolentislabs.eolent.parties.application.RelationshipNameStore
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyNumber
import com.eolentislabs.eolent.parties.domain.LegacyEntityTypes
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.parties.domain.PersonDistinctPair
import com.eolentislabs.eolent.parties.domain.RelationshipName
import jakarta.persistence.EntityManager
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

private const val STATUS_ACTIVE = "active"

/** Runs a JPQL query with named parameters. */
private fun <T> EntityManager.query(
    jpql: String,
    type: Class<T>,
    vararg parameters: Pair<String, Any?>,
    limit: Int? = null,
): List<T> {
    val query = createQuery(jpql, type)
    parameters.forEach { (name, value) -> query.setParameter(name, value) }
    limit?.let { query.setMaxResults(it) }
    return query.resultList
}

/** A `like` pattern that finds [text] anywhere, with `!` as the escape character so `%` and `_` of the text stay literal. */
private fun contains(text: String): String = "%" + text.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"

/** A keyset page: the rows after [after] (newest first), one more than [limit] to know whether there are more. */
private fun <R, T> EntityManager.page(
    entity: String,
    type: Class<R>,
    conditions: List<String>,
    parameters: List<Pair<String, Any?>>,
    limit: Int,
    after: ListPosition?,
    convert: (R) -> T,
): Page<T> {
    val all = conditions.toMutableList()
    val values = parameters.toMutableList()
    if (after != null) {
        all += "(r.createdAt < :afterAt or (r.createdAt = :afterAt and r.id < :afterId))"
        values += "afterAt" to after.createdAt
        values += "afterId" to after.id
    }
    val where = if (all.isEmpty()) "" else " where " + all.joinToString(" and ")
    val rows = query("select r from $entity r$where order by r.createdAt desc, r.id desc", type, *values.toTypedArray(), limit = limit + 1)
    return Page(rows.take(limit).map(convert), rows.size > limit)
}

internal class JpaCompanyStore(
    private val em: EntityManager,
) : CompanyStore {
    override fun flush() = em.flush()

    private fun addressesOf(companyIds: Collection<UUID>): Map<UUID, List<AddressRow>> =
        if (companyIds.isEmpty()) {
            emptyMap()
        } else {
            em
                .query(
                    "select a from AddressRow a where a.companyId in :ids",
                    AddressRow::class.java,
                    "ids" to companyIds,
                ).groupBy { it.companyId }
        }

    private fun numbersOf(companyIds: Collection<UUID>): Map<UUID, List<NumberRow>> =
        if (companyIds.isEmpty()) {
            emptyMap()
        } else {
            em
                .query(
                    "select n from NumberRow n where n.companyId in :ids",
                    NumberRow::class.java,
                    "ids" to companyIds,
                ).groupBy { it.companyId }
        }

    private fun load(rows: List<CompanyRow>): List<Company> {
        val addresses = addressesOf(rows.map { it.id })
        val numbers = numbersOf(rows.map { it.id })
        return rows.map { toCompany(it, addresses[it.id].orEmpty(), numbers[it.id].orEmpty()) }
    }

    override fun find(id: UUID): Company? = em.find(CompanyRow::class.java, id)?.let { load(listOf(it)).single() }

    override fun findMany(ids: Collection<UUID>): List<Company> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            load(
                em.query(
                    "select r from CompanyRow r where r.id in :ids",
                    CompanyRow::class.java,
                    "ids" to ids,
                ),
            )
        }

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ): List<Company> {
        val number = PartyText.number(text)
        val email = PartyText.email(text)
        val conditions = mutableListOf("lower(r.name) like :name escape '!'")
        val parameters = mutableListOf<Pair<String, Any?>>("name" to contains(text.lowercase()))
        if (number != null) {
            conditions += "r.registrationNumber = :number"
            conditions += "r.taxNumber = :number"
            conditions += "r.taxKey in :keys"
            conditions +=
                "exists (select 1 from NumberRow n where n.companyId = r.id and " +
                "(n.number = :number or (n.type = 'vat' and n.valueKey in :keys)))"
            parameters += "number" to number
            parameters += "keys" to PartyText.taxSearchKeys(number)
        }
        if (email != null) {
            conditions += "r.email like :email escape '!'"
            parameters += "email" to contains(email)
        }
        val active = if (includeDeactivated) "" else " and r.status = '$STATUS_ACTIVE'"
        val duplicates = if (duplicateTaxNumber) " and $DUPLICATE_TAX_NUMBER" else ""
        val jpql = "select r from CompanyRow r where r.erasedAt is null$active$duplicates and (${conditions.joinToString(
            " or ",
        )}) order by r.name, r.id"
        return load(em.query(jpql, CompanyRow::class.java, *parameters.toTypedArray(), limit = limit))
    }

    private fun first(
        jpql: String,
        vararg parameters: Pair<String, Any?>,
    ): UUID? = em.query(jpql, UUID::class.java, *parameters, limit = 1).firstOrNull()

    override fun findByRegistrationNumber(
        country: String,
        number: String,
        except: UUID?,
    ) = first(
        "select r.id from CompanyRow r where r.country = :c and r.registrationNumber = :n and r.id <> :x",
        "c" to country,
        "n" to number,
        "x" to (except ?: NONE),
    )

    override fun findByTaxNumber(
        country: String,
        number: String,
        except: UUID?,
    ) = first(
        "select r.id from CompanyRow r where r.country = :c and r.taxNumber = :n and r.id <> :x",
        "c" to country,
        "n" to number,
        "x" to (except ?: NONE),
    )

    override fun findByTaxKey(
        taxKey: String,
        except: UUID?,
    ) = first(
        "select r.id from CompanyRow r where r.taxKey = :k and r.id <> :x " +
            "order by case when r.taxClaim is null then 1 else 0 end, r.createdAt, r.id",
        "k" to taxKey,
        "x" to (except ?: NONE),
    )

    override fun isTaxClaimed(
        taxKey: String,
        except: UUID,
    ) = first("select r.id from CompanyRow r where r.taxClaim = :k and r.id <> :x", "k" to taxKey, "x" to except) != null

    override fun findByVatKey(
        valueKey: String,
        except: UUID,
    ) = first(
        "select n.companyId from NumberRow n where n.valueKey = :k and n.type = 'vat' and n.companyId <> :x " +
            "order by n.createdAt, n.id",
        "k" to valueKey,
        "x" to except,
    )

    override fun findByNumber(
        uniqueScope: String,
        valueKey: String,
        exceptNumberId: UUID,
    ) = first(
        "select n.companyId from NumberRow n where n.uniqueScope = :s and n.valueKey = :k and n.id <> :x",
        "s" to uniqueScope,
        "k" to valueKey,
        "x" to exceptNumberId,
    )

    override fun findByPerson(
        personId: UUID,
        except: UUID?,
    ) = first("select r.id from CompanyRow r where r.personId = :p and r.id <> :x", "p" to personId, "x" to (except ?: NONE))

    private fun listConditions(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ): List<String> =
        listOfNotNull(
            "r.status = '$STATUS_ACTIVE'".takeIf { !includeDeactivated },
            DUPLICATE_TAX_NUMBER.takeIf { duplicateTaxNumber },
        )

    override fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ): Page<Company> {
        val conditions = listConditions(includeDeactivated, duplicateTaxNumber)
        val page = em.page("CompanyRow", CompanyRow::class.java, conditions, emptyList(), limit, after) { it }
        return Page(load(page.items), page.hasMore)
    }

    override fun count(
        includeDeactivated: Boolean,
        duplicateTaxNumber: Boolean,
    ): Long {
        val conditions = listConditions(includeDeactivated, duplicateTaxNumber)
        val where = if (conditions.isEmpty()) "" else " where " + conditions.joinToString(" and ")
        return em.query("select count(r) from CompanyRow r$where", Long::class.javaObjectType).single()
    }

    override fun add(company: Company) {
        val row = CompanyRow(company.id, createdAt = company.createdAt)
        copy(company, row)
        em.persist(row)
        company.addresses.forEach { em.persist(toRow(it)) }
        company.numbers.forEach { em.persist(toRow(it)) }
    }

    override fun save(company: Company) {
        val row = em.find(CompanyRow::class.java, company.id) ?: throw ConcurrencyConflictException()
        copy(company, row)
        val existing = addressesOf(listOf(company.id))[company.id].orEmpty().associateBy { it.id }
        val wanted = company.addresses.associateBy { it.id }
        existing.filterKeys { it !in wanted }.values.forEach(em::remove)
        for (address in company.addresses) {
            val current = existing[address.id]
            if (current == null) em.persist(toRow(address)) else copy(address, current)
        }
        val stored = numbersOf(listOf(company.id))[company.id].orEmpty().associateBy { it.id }
        val numbers = company.numbers.associateBy { it.id }
        stored.filterKeys { it !in numbers }.values.forEach(em::remove)
        for (number in company.numbers) {
            val current = stored[number.id]
            if (current == null) em.persist(toRow(number)) else copy(number, current)
        }
    }

    private fun copy(
        n: CompanyNumber,
        row: NumberRow,
    ) {
        row.type = n.type
        row.number = n.value
        row.valueKey = n.valueKey
        row.country = n.country
        row.label = n.label
        row.uniqueScope = n.uniqueScope
    }

    private fun toRow(n: CompanyNumber) = NumberRow(n.id, n.companyId, createdAt = n.createdAt).also { copy(n, it) }

    private fun copy(
        c: Company,
        row: CompanyRow,
    ) {
        row.kind = c.kind
        row.name = c.name
        row.registrationNumber = c.registrationNumber
        row.taxNumber = c.taxNumber
        row.taxKey = c.taxKey
        row.taxClaim = c.taxClaim
        row.country = c.country
        row.email = c.email
        row.phone = c.phone
        row.language = c.language
        row.note = c.note
        row.personId = c.personId
        row.status = c.status
        row.erasedAt = c.erasedAt
        row.legacyId = c.legacyId
        row.etag = c.version
        row.updatedAt = c.updatedAt
    }

    private fun copy(
        a: CompanyAddress,
        row: AddressRow,
    ) {
        row.type = a.type
        row.line1 = a.line1
        row.line2 = a.line2
        row.city = a.city
        row.postalCode = a.postalCode
        row.region = a.region
        row.country = a.country
        row.isPrimary = a.isPrimary
        row.primaryMarker = if (a.isPrimary) true else null
    }

    private fun toRow(a: CompanyAddress) = AddressRow(a.id, a.companyId, createdAt = a.createdAt).also { copy(a, it) }

    private fun toCompany(
        row: CompanyRow,
        addresses: List<AddressRow>,
        numbers: List<NumberRow>,
    ): Company {
        val company = Company(row.id, row.createdAt)
        company.kind = row.kind
        company.name = row.name
        company.registrationNumber = row.registrationNumber
        company.taxNumber = row.taxNumber
        company.taxKey = row.taxKey
        company.taxClaim = row.taxClaim
        company.country = row.country
        company.email = row.email
        company.phone = row.phone
        company.language = row.language
        company.note = row.note
        company.personId = row.personId
        company.status = row.status
        company.erasedAt = row.erasedAt
        company.legacyId = row.legacyId
        company.version = row.etag
        company.updatedAt = row.updatedAt
        addresses.sortedWith(compareBy({ it.createdAt }, { it.id })).forEach {
            val address = CompanyAddress(it.id, it.companyId, it.createdAt)
            address.type = it.type
            address.line1 = it.line1
            address.line2 = it.line2
            address.city = it.city
            address.postalCode = it.postalCode
            address.region = it.region
            address.country = it.country
            address.isPrimary = it.isPrimary
            company.addresses += address
        }
        numbers.sortedWith(compareBy({ it.createdAt }, { it.id })).forEach {
            val number = CompanyNumber(it.id, it.companyId, it.createdAt)
            number.type = it.type
            number.value = it.number
            number.valueKey = it.valueKey
            number.country = it.country
            number.label = it.label
            number.uniqueScope = it.uniqueScope
            company.numbers += number
        }
        return company
    }

    private companion object {
        /** An id that no row has: a comparison with "except nothing". */
        val NONE = UUID(0, 0)

        /** PRD C6: the companies whose comparison form another company of the tenant has. */
        const val DUPLICATE_TAX_NUMBER =
            "r.taxKey is not null and exists (select 1 from CompanyRow o where o.taxKey = r.taxKey and o.id <> r.id)"
    }
}

internal class JpaPersonStore(
    private val em: EntityManager,
) : PersonStore {
    override fun flush() = em.flush()

    override fun find(id: UUID): Person? = em.find(PersonRow::class.java, id)?.let(::toPerson)

    override fun findMany(ids: Collection<UUID>): List<Person> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            em
                .query(
                    "select r from PersonRow r where r.id in :ids",
                    PersonRow::class.java,
                    "ids" to ids,
                ).map(::toPerson)
        }

    override fun search(
        text: String,
        limit: Int,
        includeDeactivated: Boolean,
    ): List<Person> {
        val words = PartyText.plain(text).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        val email = PartyText.email(text)
        val parameters = mutableListOf<Pair<String, Any?>>()
        val clauses =
            words.mapIndexed { i, word ->
                parameters += "w$i" to contains(word)
                val byName = "r.nameKey like :w$i escape '!'"
                if (email == null) {
                    byName
                } else {
                    parameters += "e$i" to contains(email)
                    "($byName or (r.email is not null and r.email like :e$i escape '!'))"
                }
            }
        val active = if (includeDeactivated) "" else " and r.status = '$STATUS_ACTIVE'"
        val jpql = "select r from PersonRow r where r.erasedAt is null$active and ${clauses.joinToString(
            " and ",
        )} order by r.lastName, r.firstName, r.id"
        return em.query(jpql, PersonRow::class.java, *parameters.toTypedArray(), limit = limit).map(::toPerson)
    }

    override fun findByEmail(
        email: String,
        except: UUID?,
    ): UUID? =
        em
            .query(
                "select r.id from PersonRow r where r.email = :e and r.id <> :x",
                UUID::class.java,
                "e" to email,
                "x" to (except ?: UUID(0, 0)),
                limit = 1,
            ).firstOrNull()

    override fun findNamesakes(
        nameKey: String,
        except: UUID?,
    ): List<Person> =
        em
            .query(
                "select r from PersonRow r where r.nameKey = :k and r.erasedAt is null and r.id <> :x",
                PersonRow::class.java,
                "k" to nameKey,
                "x" to (except ?: UUID(0, 0)),
            ).map(::toPerson)

    override fun distinctIds(personId: UUID): List<UUID> =
        em.query("select p.personBId from DistinctPairRow p where p.personAId = :id", UUID::class.java, "id" to personId)

    override fun list(
        limit: Int,
        after: ListPosition?,
        includeDeactivated: Boolean,
    ): Page<Person> {
        val conditions = if (includeDeactivated) emptyList() else listOf("r.status = '$STATUS_ACTIVE'")
        return em.page("PersonRow", PersonRow::class.java, conditions, emptyList(), limit, after, ::toPerson)
    }

    override fun count(includeDeactivated: Boolean): Long {
        val where = if (includeDeactivated) "" else " where r.status = '$STATUS_ACTIVE'"
        return em.query("select count(r) from PersonRow r$where", Long::class.javaObjectType).single()
    }

    override fun findLinkedCompany(personId: UUID): UUID? =
        em.query("select r.id from CompanyRow r where r.personId = :p", UUID::class.java, "p" to personId, limit = 1).firstOrNull()

    override fun findLinkedCompanies(personIds: Collection<UUID>): Map<UUID, UUID> =
        if (personIds.isEmpty()) {
            emptyMap()
        } else {
            em
                .query(
                    "select r.personId, r.id from CompanyRow r where r.personId in :ids",
                    Array<Any?>::class.java,
                    "ids" to personIds,
                ).associate { (it[0] as UUID) to (it[1] as UUID) }
        }

    override fun add(person: Person) {
        val row = PersonRow(person.id, createdAt = person.createdAt)
        copy(person, row)
        em.persist(row)
    }

    override fun save(person: Person) {
        copy(person, em.find(PersonRow::class.java, person.id) ?: throw ConcurrencyConflictException())
    }

    override fun addPair(pair: PersonDistinctPair) {
        em.persist(DistinctPairRow(pair.personAId, pair.personBId, pair.confirmedBy, pair.confirmedAt))
    }

    private fun copy(
        p: Person,
        row: PersonRow,
    ) {
        row.firstName = p.firstName
        row.lastName = p.lastName
        row.title = p.title
        row.email = p.email
        row.phone = p.phone
        row.language = p.language
        row.note = p.note
        row.nameKey = p.nameKey
        row.status = p.status
        row.erasedAt = p.erasedAt
        row.legacyId = p.legacyId
        row.etag = p.version
        row.updatedAt = p.updatedAt
    }

    private fun toPerson(row: PersonRow): Person {
        val p = Person(row.id, row.createdAt)
        p.firstName = row.firstName
        p.lastName = row.lastName
        p.title = row.title
        p.email = row.email
        p.phone = row.phone
        p.language = row.language
        p.note = row.note
        p.nameKey = row.nameKey
        p.status = row.status
        p.erasedAt = row.erasedAt
        p.legacyId = row.legacyId
        p.version = row.etag
        p.updatedAt = row.updatedAt
        return p
    }
}

internal class JpaRelationshipNameStore(
    private val em: EntityManager,
) : RelationshipNameStore {
    override fun flush() = em.flush()

    private fun load(rows: List<RelationshipNameRow>): List<RelationshipName> {
        if (rows.isEmpty()) return emptyList()
        val texts =
            em.query(
                "select t from NameTextRow t where t.relationshipNameId in :ids",
                NameTextRow::class.java,
                "ids" to rows.map { it.id },
            )
        return rows.map { row ->
            RelationshipName(row.id, row.createdAt).also { name ->
                name.code = row.code
                name.isActive = row.isActive
                name.legacyId = row.legacyId
                name.version = row.etag
                name.updatedAt = row.updatedAt
                texts.filter { it.relationshipNameId == row.id }.sortedBy { it.language }.forEach { name.texts[it.language] = it.text }
            }
        }
    }

    override fun find(id: UUID) = em.find(RelationshipNameRow::class.java, id)?.let { load(listOf(it)).single() }

    override fun findMany(ids: Collection<UUID>): List<RelationshipName> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            load(
                em.query(
                    "select r from RelationshipNameRow r where r.id in :ids",
                    RelationshipNameRow::class.java,
                    "ids" to ids,
                ),
            )
        }

    override fun list(includeDeactivated: Boolean): List<RelationshipName> {
        val where = if (includeDeactivated) "" else " where r.isActive = true"
        return load(em.query("select r from RelationshipNameRow r$where order by r.code", RelationshipNameRow::class.java))
    }

    override fun findByCode(code: String): UUID? =
        em.query("select r.id from RelationshipNameRow r where r.code = :c", UUID::class.java, "c" to code, limit = 1).firstOrNull()

    override fun count(): Long = em.query("select count(r) from RelationshipNameRow r", Long::class.javaObjectType).single()

    override fun add(name: RelationshipName) {
        val row = RelationshipNameRow(name.id, createdAt = name.createdAt)
        copy(name, row)
        em.persist(row)
        // The name first: its texts point at it.
        em.flush()
        name.texts.forEach { (language, text) -> em.persist(NameTextRow(name.id, language, text)) }
    }

    override fun save(name: RelationshipName) {
        copy(name, em.find(RelationshipNameRow::class.java, name.id) ?: throw ConcurrencyConflictException())
        val existing =
            em
                .query(
                    "select t from NameTextRow t where t.relationshipNameId = :id",
                    NameTextRow::class.java,
                    "id" to name.id,
                ).associateBy {
                    it.language
                }
        existing.filterKeys { it !in name.texts }.values.forEach(em::remove)
        for ((language, text) in name.texts) {
            val current = existing[language]
            if (current == null) em.persist(NameTextRow(name.id, language, text)) else current.text = text
        }
    }

    private fun copy(
        n: RelationshipName,
        row: RelationshipNameRow,
    ) {
        row.code = n.code
        row.isActive = n.isActive
        row.legacyId = n.legacyId
        row.etag = n.version
        row.updatedAt = n.updatedAt
    }
}

internal class JpaMembershipStore(
    private val em: EntityManager,
) : MembershipStore {
    override fun flush() = em.flush()

    override fun find(id: UUID) = em.find(MembershipRow::class.java, id)?.let(::toMembership)

    override fun findMany(ids: Collection<UUID>): List<Membership> =
        if (ids.isEmpty()) {
            emptyList()
        } else {
            em
                .query(
                    "select r from MembershipRow r where r.id in :ids",
                    MembershipRow::class.java,
                    "ids" to ids,
                ).map(::toMembership)
        }

    override fun listForCompany(companyId: UUID) =
        em.query("select r from MembershipRow r where r.companyId = :id", MembershipRow::class.java, "id" to companyId).map(::toMembership)

    override fun listForPerson(personId: UUID) =
        em.query("select r from MembershipRow r where r.personId = :id", MembershipRow::class.java, "id" to personId).map(::toMembership)

    override fun findOverlapping(
        companyId: UUID,
        personId: UUID,
        relationshipNameId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ): Membership? {
        val parameters =
            mutableListOf<Pair<String, Any?>>(
                "c" to companyId,
                "p" to personId,
                "n" to relationshipNameId,
                "x" to (except ?: UUID(0, 0)),
                "first" to firstDay,
            )
        if (lastDay != null) parameters += "last" to lastDay
        return em
            .query(
                "select r from MembershipRow r where r.companyId = :c and r.personId = :p and r.relationshipNameId = :n and r.id <> :x" +
                    (if (lastDay != null) " and r.validFrom <= :last" else "") +
                    " and (r.validTo is null or r.validTo >= :first) order by r.createdAt, r.id",
                MembershipRow::class.java,
                *parameters.toTypedArray(),
                limit = 1,
            ).firstOrNull()
            ?.let(::toMembership)
    }

    override fun findNamesakeOverlaps(
        companyId: UUID,
        relationshipNameId: UUID,
        nameKey: String,
        personId: UUID,
        firstDay: LocalDate,
        lastDay: LocalDate?,
        except: UUID?,
    ): List<Membership> {
        val parameters =
            mutableListOf<Pair<String, Any?>>(
                "c" to companyId,
                "n" to relationshipNameId,
                "x" to (except ?: UUID(0, 0)),
                "k" to nameKey,
                "p" to personId,
                "first" to firstDay,
            )
        if (lastDay != null) parameters += "last" to lastDay
        return em
            .query(
                "select m from MembershipRow m, PersonRow p where m.personId = p.id and m.companyId = :c and m.relationshipNameId = :n " +
                    "and m.id <> :x and p.nameKey = :k and p.erasedAt is null and p.id <> :p" +
                    (if (lastDay != null) " and m.validFrom <= :last" else "") +
                    " and (m.validTo is null or m.validTo >= :first) order by m.createdAt, m.id",
                MembershipRow::class.java,
                *parameters.toTypedArray(),
            ).map(::toMembership)
    }

    override fun subordinatesOf(managerId: UUID) =
        em
            .query(
                "select r from MembershipRow r where r.reportsToMembershipId = :id",
                MembershipRow::class.java,
                "id" to managerId,
            ).map(::toMembership)

    private fun conditions(filter: MembershipFilter): Pair<List<String>, List<Pair<String, Any?>>> {
        val conditions = mutableListOf<String>()
        val parameters = mutableListOf<Pair<String, Any?>>()
        filter.companyId?.let {
            conditions += "r.companyId = :company"
            parameters += "company" to it
        }
        filter.personId?.let {
            conditions += "r.personId = :person"
            parameters += "person" to it
        }
        filter.relationshipNameId?.let {
            conditions += "r.relationshipNameId = :name"
            parameters += "name" to it
        }
        filter.asOf?.let {
            conditions += "r.validFrom <= :day and (r.validTo is null or r.validTo >= :day)"
            parameters += "day" to it
        }
        return conditions to parameters
    }

    override fun list(
        limit: Int,
        after: ListPosition?,
        filter: MembershipFilter,
    ): Page<Membership> {
        val (conditions, parameters) = conditions(filter)
        return em.page("MembershipRow", MembershipRow::class.java, conditions, parameters, limit, after, ::toMembership)
    }

    override fun count(filter: MembershipFilter): Long {
        val (conditions, parameters) = conditions(filter)
        val where = if (conditions.isEmpty()) "" else " where " + conditions.joinToString(" and ")
        return em.query("select count(r) from MembershipRow r$where", Long::class.javaObjectType, *parameters.toTypedArray()).single()
    }

    override fun add(membership: Membership) {
        val row =
            MembershipRow(
                membership.id,
                membership.companyId,
                membership.personId,
                membership.relationshipNameId,
                createdAt = membership.createdAt,
            )
        copy(membership, row)
        em.persist(row)
    }

    override fun save(membership: Membership) {
        copy(membership, em.find(MembershipRow::class.java, membership.id) ?: throw ConcurrencyConflictException())
    }

    private fun copy(
        m: Membership,
        row: MembershipRow,
    ) {
        row.position = m.position
        row.validFrom = m.validFrom
        row.validTo = m.validTo
        row.reportsToMembershipId = m.reportsToMembershipId
        row.legacyId = m.legacyId
        row.etag = m.version
        row.updatedAt = m.updatedAt
    }

    private fun toMembership(row: MembershipRow): Membership {
        val m = Membership(row.id, row.companyId, row.personId, row.relationshipNameId, row.createdAt)
        m.position = row.position
        m.validFrom = row.validFrom
        m.validTo = row.validTo
        m.reportsToMembershipId = row.reportsToMembershipId
        m.legacyId = row.legacyId
        m.version = row.etag
        m.updatedAt = row.updatedAt
        return m
    }
}

internal class JpaErasureStore(
    private val em: EntityManager,
) : ErasureStore {
    override fun flush() = em.flush()

    override fun addTombstone(
        entityType: String,
        keyHash: String,
        erasedAt: Instant,
    ) {
        if (em.find(TombstoneRow::class.java, TombstoneKey(entityType, keyHash)) ==
            null
        ) {
            em.persist(TombstoneRow(entityType, keyHash, erasedAt))
        }
    }

    override fun hasTombstone(
        entityType: String,
        keyHash: String,
    ) = em.find(TombstoneRow::class.java, TombstoneKey(entityType, keyHash)) != null

    override fun removePairsOf(personId: UUID) {
        // The rows of the pair table are removed before the person is written: a bulk statement, confined to the tenant like any other.
        em.flush()
        em
            .createQuery(
                "delete from DistinctPairRow p where p.personAId = :id or p.personBId = :id",
            ).setParameter("id", personId)
            .executeUpdate()
    }
}

internal class JpaLegacyStore(
    private val em: EntityManager,
) : LegacyStore {
    private fun entity(entityType: String): String =
        when (entityType) {
            LegacyEntityTypes.COMPANY -> "CompanyRow"
            LegacyEntityTypes.PERSON -> "PersonRow"
            LegacyEntityTypes.MEMBERSHIP -> "MembershipRow"
            LegacyEntityTypes.RELATIONSHIP_NAME -> "RelationshipNameRow"
            else -> throw IllegalArgumentException("Unknown entity type $entityType")
        }

    override fun find(
        entityType: String,
        legacyId: String,
    ): UUID? =
        em
            .query(
                "select r.id from ${entity(entityType)} r where r.legacyId = :l",
                UUID::class.java,
                "l" to legacyId,
                limit = 1,
            ).firstOrNull()

    override fun get(
        entityType: String,
        id: UUID,
    ): String? {
        val row = em.find(rowClass(entityType), id) ?: return LegacyStore.RECORD_MISSING
        val erased = (row as? CompanyRow)?.erasedAt != null || (row as? PersonRow)?.erasedAt != null
        if (erased) return LegacyStore.RECORD_ERASED
        return when (row) {
            is CompanyRow -> row.legacyId
            is PersonRow -> row.legacyId
            is MembershipRow -> row.legacyId
            is RelationshipNameRow -> row.legacyId
            else -> null
        }
    }

    override fun set(
        entityType: String,
        id: UUID,
        legacyId: String,
    ) {
        when (val row = em.find(rowClass(entityType), id) ?: throw ConcurrencyConflictException()) {
            is CompanyRow -> row.legacyId = legacyId
            is PersonRow -> row.legacyId = legacyId
            is MembershipRow -> row.legacyId = legacyId
            is RelationshipNameRow -> row.legacyId = legacyId
        }
    }

    private fun rowClass(entityType: String): Class<*> =
        when (entityType) {
            LegacyEntityTypes.COMPANY -> CompanyRow::class.java
            LegacyEntityTypes.PERSON -> PersonRow::class.java
            LegacyEntityTypes.MEMBERSHIP -> MembershipRow::class.java
            LegacyEntityTypes.RELATIONSHIP_NAME -> RelationshipNameRow::class.java
            else -> throw IllegalArgumentException("Unknown entity type $entityType")
        }
}
