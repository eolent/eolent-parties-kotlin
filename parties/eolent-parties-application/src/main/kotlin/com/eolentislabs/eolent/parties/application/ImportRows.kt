package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.parties.domain.PartyText
import java.util.Locale
import java.util.UUID

/** What the import of companies (PRD IM1) asks about a row before, or instead of, creating it. */
public class CompanyImportRows(
    private val store: CompanyStore,
) {
    /** Checks a request as a create does and writes nothing: the import asks it for a row that it then skips. */
    public fun validate(request: CreateCompany) {
        CompanyDraft.from(request).validate()
    }

    /**
     * What names a company in an import (PRD C3): the country and the registration number as a creation stores them, or
     * null when one is missing.
     */
    public fun key(request: CreateCompany): Pair<String, String>? {
        val country = PartyText.clean(request.country)?.uppercase(Locale.ROOT) ?: return null
        return PartyText.number(request.registrationNumber)?.let { country to it }
    }

    /** The id of the company of the current tenant with the registration number of [request] in its country, or null. */
    public fun find(request: CreateCompany): UUID? =
        key(request)?.let { (country, number) -> store.findByRegistrationNumber(country, number, null) }
}

/** What the import of people (PRD IM1) asks about a row before, or instead of, creating it. */
public class PersonImportRows(
    private val store: PersonStore,
) {
    /** Checks a request as a create does and writes nothing: the import asks it for a row that it then skips. */
    public fun validate(request: CreatePerson) {
        PersonDraft.from(request).validate()
    }

    /** What names a person in an import (PRD P3): the e-mail address as it is stored, or null. */
    public fun key(request: CreatePerson): String? = PartyText.email(request.email)

    /** The id of the person of the current tenant with the e-mail address of [request], or null. */
    public fun find(request: CreatePerson): UUID? = key(request)?.let { store.findByEmail(it, null) }

    /** The people of the current tenant who have one of these e-mail addresses, in the stored form: address and id. */
    public fun idsByEmail(emails: Collection<String>): List<Pair<String, UUID>> =
        if (emails.isEmpty()) emptyList() else store.findByEmails(emails)
}
