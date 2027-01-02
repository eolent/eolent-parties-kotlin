package com.eolentislabs.eolent.parties.infrastructure

import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyNumber

// Between the company of the domain and its rows.

internal fun copy(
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

internal fun toRow(n: CompanyNumber) = NumberRow(n.id, n.companyId, createdAt = n.createdAt).also { copy(n, it) }

internal fun copy(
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
    row.tradeName = c.tradeName
    row.taxRegime = c.taxRegime
    row.stateRegistration = c.stateRegistration
    row.personId = c.personId
    row.status = c.status
    row.erasedAt = c.erasedAt
    row.legacyId = c.legacyId
    row.etag = c.version
    row.updatedAt = c.updatedAt
}

internal fun copy(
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

internal fun toRow(a: CompanyAddress) = AddressRow(a.id, a.companyId, createdAt = a.createdAt).also { copy(a, it) }

internal fun toCompany(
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
    company.tradeName = row.tradeName
    company.taxRegime = row.taxRegime
    company.stateRegistration = row.stateRegistration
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
