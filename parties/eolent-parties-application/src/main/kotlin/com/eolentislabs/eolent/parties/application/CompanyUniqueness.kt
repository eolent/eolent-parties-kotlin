package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyNumber
import com.eolentislabs.eolent.parties.domain.CompanyNumberTypes

/** What a company or a further number may not share with another of the tenant (PRD C3, C6, C8). */
internal class CompanyUniqueness(
    private val store: CompanyStore,
) {
    // C3 (the number as written, per country) and, when asked, C6 (the comparison form, across countries): one item for the
    // tax number.
    fun refuseCompany(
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

    // C8: one number of a type and country per company, and a type, country and value once per tenant (not for "other"); a
    // vat number is compared with every tax number (C6).
    fun refuseNumber(
        company: Company,
        number: CompanyNumber,
    ) {
        val scope = number.uniqueScope ?: return
        if (company.numbers.any { it.id != number.id && it.uniqueScope == scope }) {
            Refusals.refuse("Parties.Company.NumberTypeExists", "type")
        }
        var code = "Parties.Company.NumberExists"
        var holder = store.findByNumber(scope, number.valueKey, number.id)
        // Only a VAT number is compared with the tax numbers (PRD C8): "tax" is by definition a domestic number that is not the
        // VAT number, so an equal value of the two is no sign of the same company.
        if (number.type == CompanyNumberTypes.VAT) {
            holder = holder ?: store.findByVatKey(number.valueKey, company.id)
            if (holder == null) {
                code = "Parties.Company.TaxNumberExists"
                holder = store.findByTaxKey(number.valueKey, company.id)
            }
        }
        holder?.let { throw ValidationException(listOf(Refusals.duplicate(code, "value", it))) }
    }
}
