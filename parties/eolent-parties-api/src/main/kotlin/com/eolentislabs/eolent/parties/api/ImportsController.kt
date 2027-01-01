package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.web.api.ImportAction
import com.eolentislabs.eolent.web.api.ImportEndpoints
import com.eolentislabs.eolent.web.api.ImportResponse
import com.eolentislabs.eolent.web.security.EolentOperation
import jakarta.servlet.http.HttpServletRequest
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RestController

/**
 * The import of companies and of people (hub spec/import.md, PRD IM1). The kernel does the work; [PartiesImports] says
 * what a row is.
 */
@RestController
public class ImportsController(
    private val imports: ImportEndpoints,
    private val companies: ImportAction<CreateCompany>,
    private val people: ImportAction<CreatePerson>,
) {
    @PostMapping("/api/v1/companies/actions/import")
    @EolentOperation(
        "partiesCompaniesImport",
        idempotent = true,
        alsoRequires = ["Parties.Companies.Create"],
        dryRunUnkeyed = true,
    )
    public fun importCompanies(request: HttpServletRequest): ImportResponse = imports.run(companies, request)

    @PostMapping("/api/v1/people/actions/import")
    @EolentOperation(
        "partiesPeopleImport",
        idempotent = true,
        alsoRequires = ["Parties.People.Create"],
        dryRunUnkeyed = true,
    )
    public fun importPeople(request: HttpServletRequest): ImportResponse = imports.run(people, request)
}
