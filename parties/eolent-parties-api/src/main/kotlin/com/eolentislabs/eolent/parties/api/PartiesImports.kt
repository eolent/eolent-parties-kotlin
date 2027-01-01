package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem
import com.eolentislabs.eolent.parties.application.CompanyImportRows
import com.eolentislabs.eolent.parties.application.CompanyService
import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.parties.application.PersonImportRows
import com.eolentislabs.eolent.parties.application.PersonService
import com.eolentislabs.eolent.web.api.ImportAction
import com.eolentislabs.eolent.web.api.ImportKey
import com.eolentislabs.eolent.web.api.ImportMatch
import com.eolentislabs.eolent.web.api.ImportReference
import java.util.UUID

private const val MODULE = "parties"

/**
 * What a row of an imported company or person is (PRD IM1): the body of the ordinary create, made by the ordinary use
 * case, so every rule of a create holds for every row, also between two rows of one request. A create takes one address,
 * so a row can say that one; further addresses, further numbers and memberships are not properties of a create.
 */
internal object PartiesImports {
    // A company is named by its registration number in its country (PRD C3): a row without both has no key. A tax number is
    // not a key; a clash on it is an error of the row (C6).
    fun companies(
        companies: CompanyService,
        rows: CompanyImportRows,
        people: PersonImportRows,
        mayReadPeople: () -> Boolean,
    ): ImportAction<CreateCompany> =
        ImportAction(
            module = MODULE,
            entity = "Company",
            collectionPath = "/api/v1/companies",
            operationPrefix = "partiesCompanies",
            importPermission = "Parties.Companies.Import",
            createPermission = "Parties.Companies.Create",
            properties = COMPANY_PROPERTIES,
            read = ::company,
            validate = rows::validate,
            create = { companies.create(it).id },
            key = ImportKey("registrationNumber", of = rows::key, find = rows::find),
            // The person of a self-employed company (C7), named by the e-mail address. Only people the caller can see are
            // matched (spec/import.md section 4): without Parties.People.Read nobody is, so an import does not tell whether
            // an address is known.
            references =
                listOf(
                    ImportReference(
                        "personId",
                        find = { emails ->
                            if (mayReadPeople()) people.idsByEmail(emails).map { ImportMatch(it.first, it.second) } else emptyList()
                        },
                    ),
                ),
        )

    // A person is named by the e-mail address, unique in the tenant: a row without one has no key.
    fun people(
        people: PersonService,
        rows: PersonImportRows,
    ): ImportAction<CreatePerson> =
        ImportAction(
            module = MODULE,
            entity = "Person",
            collectionPath = "/api/v1/people",
            operationPrefix = "partiesPeople",
            importPermission = "Parties.People.Import",
            createPermission = "Parties.People.Create",
            properties = PERSON_PROPERTIES,
            read = ::person,
            validate = rows::validate,
            create = { people.create(it).id },
            key = ImportKey("email", of = rows::key, find = rows::find),
        )

    private val COMPANY_PROPERTIES =
        setOf(
            "name",
            "kind",
            "registrationNumber",
            "taxNumber",
            "country",
            "email",
            "phone",
            "language",
            "note",
            "personId",
            "addressLine1",
            "addressLine2",
            "addressCity",
            "addressPostalCode",
            "addressRegion",
            "addressCountry",
        )

    private val PERSON_PROPERTIES =
        setOf("firstName", "lastName", "title", "email", "phone", "language", "note", "confirmDistinct")

    private fun company(values: Map<String, Any?>): CreateCompany {
        val row = RowValues(values)
        val company =
            CreateCompany(
                row.text("name"),
                row.text("kind"),
                row.text("registrationNumber"),
                row.text("taxNumber"),
                row.text("country"),
                row.text("email"),
                row.text("phone"),
                row.text("language"),
                row.text("note"),
                row.id("personId"),
                row.text("addressLine1"),
                row.text("addressLine2"),
                row.text("addressCity"),
                row.text("addressPostalCode"),
                row.text("addressRegion"),
                row.text("addressCountry"),
            )
        row.throwIfAny()
        return company
    }

    private fun person(values: Map<String, Any?>): CreatePerson {
        val row = RowValues(values)
        val person =
            CreatePerson(
                row.text("firstName"),
                row.text("lastName"),
                row.text("title"),
                row.text("email"),
                row.text("phone"),
                row.text("language"),
                row.text("note"),
                row.flag("confirmDistinct"),
            )
        row.throwIfAny()
        return person
    }
}

// The values of a row in the types of the create request: a value of another type is Eolent.Validation.Invalid, never
// converted.
private class RowValues(
    private val values: Map<String, Any?>,
) {
    private val problems = mutableListOf<ValidationItem>()

    fun text(name: String): String? = typed<String>(name)

    fun flag(name: String): Boolean = typed<Boolean>(name) ?: false

    fun id(name: String): UUID? {
        val text = text(name) ?: return null
        val id = runCatching { UUID.fromString(text) }.getOrNull()?.takeIf { it.toString() == text.lowercase() }
        if (id == null) invalid(name)
        return id
    }

    fun throwIfAny() {
        if (problems.isNotEmpty()) throw ValidationException(problems.toList())
    }

    private inline fun <reified T> typed(name: String): T? {
        val value = values[name]
        if (value != null && value !is T) invalid(name)
        return value as? T
    }

    private fun invalid(name: String) {
        problems += ValidationItem(PlatformErrors.Items.INVALID, ProblemLocation.Pointer("/$name"))
    }
}
