package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.parties.application.CompanyService
import com.eolentislabs.eolent.parties.application.CreateAddress
import com.eolentislabs.eolent.parties.application.CreateCompany
import com.eolentislabs.eolent.parties.application.CreateCompanyNumber
import com.eolentislabs.eolent.parties.application.ErasureService
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.web.api.EolentList
import com.eolentislabs.eolent.web.api.ListCursors
import com.eolentislabs.eolent.web.api.ListFilter
import com.eolentislabs.eolent.web.api.ListPage
import com.eolentislabs.eolent.web.api.ListRequest
import com.eolentislabs.eolent.web.api.page
import com.eolentislabs.eolent.web.security.EolentOperation
import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.annotation.JsonSetter
import com.fasterxml.jackson.annotation.Nulls
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID
import io.swagger.v3.oas.annotations.parameters.RequestBody as SwaggerRequestBody

/** An address of a company, as the API shows it. */
public data class AddressResponse(
    val id: UUID,
    val type: String,
    val line1: String,
    val line2: String?,
    val city: String,
    val postalCode: String?,
    val region: String?,
    val country: String,
    @get:JsonProperty("isPrimary")
    @param:JsonProperty("isPrimary")
    val isPrimary: Boolean,
)

/** A company, as the API shows it. */
public data class CompanyResponse(
    val id: UUID,
    val name: String,
    val kind: String,
    val registrationNumber: String?,
    val taxNumber: String?,
    val country: String?,
    val email: String?,
    val phone: String?,
    val language: String?,
    val note: String?,
    val status: String,
    @get:JsonProperty("isErased")
    @param:JsonProperty("isErased")
    val isErased: Boolean,
    val addresses: List<AddressResponse>,
    val version: String,
    val createdAt: Instant,
    val updatedAt: Instant,
    val personId: UUID?,
    val numbers: List<CompanyNumberResponse>,
    val tradeName: String?,
    val taxRegime: String?,
    val stateRegistration: String?,
)

/** A further registration number, as the API shows it (PRD C8). */
public data class CompanyNumberResponse(
    val id: UUID,
    val type: String,
    val value: String,
    val country: String?,
    val label: String?,
)

/** The body of `partiesCompanyNumbersUpdate` (JSON Merge Patch). */
public data class UpdateCompanyNumberBody(
    val type: String? = null,
    val value: String? = null,
    val country: String? = null,
    val label: String? = null,
)

/** The body of `partiesCompanyAddressesCreate`: every property of an address is named, a missing one is null and refused by the rules. */
public data class CreateAddressBody(
    val type: String?,
    val line1: String?,
    val line2: String?,
    val city: String?,
    val postalCode: String?,
    val region: String?,
    val country: String?,
    // Optional, false when absent: an absent boolean is the empty value (false), not a null that a primitive refuses.
    @get:JsonProperty("isPrimary")
    @param:JsonProperty("isPrimary")
    @param:JsonSetter(nulls = Nulls.AS_EMPTY)
    val isPrimary: Boolean = false,
)

/** The body of `partiesCompaniesUpdate` (JSON Merge Patch): only what it names changes. */
public data class UpdateCompanyBody(
    val name: String? = null,
    val kind: String? = null,
    val registrationNumber: String? = null,
    val taxNumber: String? = null,
    val country: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    val personId: UUID? = null,
    val tradeName: String? = null,
    val taxRegime: String? = null,
    val stateRegistration: String? = null,
)

/** The body of `partiesCompanyAddressesUpdate` (JSON Merge Patch). */
public data class UpdateAddressBody(
    val type: String? = null,
    val line1: String? = null,
    val line2: String? = null,
    val city: String? = null,
    val postalCode: String? = null,
    val region: String? = null,
    val country: String? = null,
    @get:JsonProperty("isPrimary")
    @param:JsonProperty("isPrimary")
    val isPrimary: Boolean? = null,
)

internal fun show(c: Company) =
    CompanyResponse(
        c.id,
        c.name,
        c.kind,
        c.registrationNumber,
        c.taxNumber,
        c.country,
        c.email,
        c.phone,
        c.language,
        c.note,
        c.status,
        c.isErased,
        c.addresses.sortedWith(compareBy({ it.createdAt }, { it.id })).map {
            AddressResponse(it.id, it.type, it.line1, it.line2, it.city, it.postalCode, it.region, it.country, it.isPrimary)
        },
        c.version,
        c.createdAt,
        c.updatedAt,
        c.personId,
        c.numbers.sortedWith(compareBy({ it.createdAt }, { it.id })).map {
            CompanyNumberResponse(it.id, it.type, it.value, it.country, it.label)
        },
        c.tradeName,
        c.taxRegime,
        c.stateRegistration,
    )

/** The company operations of the manifest (`partiesCompan*`). */
@RestController
public class CompaniesController(
    private val companies: CompanyService,
    private val erasure: ErasureService,
    private val cursors: ListCursors,
) {
    @GetMapping("/api/v1/companies")
    @EolentOperation("partiesCompaniesList")
    @EolentList(
        filters = [ListFilter("status"), ListFilter("duplicateTaxNumber")],
        sortable = ["createdAt"],
        defaultSort = "-createdAt",
        searchable = true,
    )
    public fun list(request: ListRequest): ListPage<CompanyResponse> {
        requireNewestFirst(request)
        val deactivated = includeDeactivated(request)
        val duplicates = duplicateTaxNumber(request)
        val total = if (request.includeTotal) companies.count(deactivated, duplicates, request.search) else null
        val page = companies.list(request.limit, position(request), deactivated, duplicates, request.search)
        return cursors.page(page.items.map(::show), request, page.hasMore, { cursorPosition(it.createdAt, it.id) }, total)
    }

    @PostMapping("/api/v1/companies")
    @EolentOperation("partiesCompaniesCreate", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun create(
        @RequestBody body: CreateCompany,
        response: HttpServletResponse,
    ): CompanyResponse {
        val company = companies.create(body)
        response.setHeader("Location", "/api/v1/companies/${company.id}")
        return shown(company, response)
    }

    @GetMapping("/api/v1/companies/{companyId}")
    @EolentOperation("partiesCompaniesGet")
    public fun get(
        @PathVariable companyId: String,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.getRequired(id(companyId)), response)

    @PatchMapping("/api/v1/companies/{companyId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentOperation("partiesCompaniesUpdate", ifMatch = true)
    public fun update(
        @PathVariable companyId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdateCompanyBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.update(id(companyId), patch) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/companies/{companyId}/deactivate")
    @EolentOperation("partiesCompaniesDeactivate", ifMatch = true)
    public fun deactivate(
        @PathVariable companyId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.deactivate(id(companyId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/companies/{companyId}/reactivate")
    @EolentOperation("partiesCompaniesReactivate", ifMatch = true)
    public fun reactivate(
        @PathVariable companyId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.reactivate(id(companyId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/companies/{companyId}/erase")
    @EolentOperation("partiesCompaniesErase", idempotent = true, ifMatch = true)
    public fun erase(
        @PathVariable companyId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(erasure.eraseCompany(id(companyId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/companies/{companyId}/addresses")
    @EolentOperation("partiesCompanyAddressesCreate", idempotent = true, ifMatch = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun createAddress(
        @PathVariable companyId: String,
        @RequestBody body: CreateAddressBody,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse {
        val address =
            CreateAddress(body.type, body.line1, body.line2, body.city, body.postalCode, body.region, body.country, body.isPrimary)
        val company = companies.addAddress(id(companyId), address) { request.requireIfMatch(it.version) }
        response.setHeader("Location", "/api/v1/companies/${company.id}/addresses/${company.addresses.last().id}")
        return shown(company, response)
    }

    @PatchMapping("/api/v1/companies/{companyId}/addresses/{addressId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentOperation("partiesCompanyAddressesUpdate", ifMatch = true)
    public fun updateAddress(
        @PathVariable companyId: String,
        @PathVariable addressId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdateAddressBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse =
        shown(companies.updateAddress(id(companyId), id(addressId), patch) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/companies/{companyId}/numbers")
    @EolentOperation("partiesCompanyNumbersCreate", idempotent = true, ifMatch = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun createNumber(
        @PathVariable companyId: String,
        @RequestBody body: CreateCompanyNumber,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse {
        val company = companies.addNumber(id(companyId), body) { request.requireIfMatch(it.version) }
        response.setHeader("Location", "/api/v1/companies/${company.id}/numbers/${company.numbers.last().id}")
        return shown(company, response)
    }

    @PatchMapping("/api/v1/companies/{companyId}/numbers/{numberId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentOperation("partiesCompanyNumbersUpdate", ifMatch = true)
    public fun updateNumber(
        @PathVariable companyId: String,
        @PathVariable numberId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdateCompanyNumberBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.updateNumber(id(companyId), id(numberId), patch) { request.requireIfMatch(it.version) }, response)

    @DeleteMapping("/api/v1/companies/{companyId}/numbers/{numberId}")
    @EolentOperation("partiesCompanyNumbersDelete", ifMatch = true)
    public fun deleteNumber(
        @PathVariable companyId: String,
        @PathVariable numberId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.removeNumber(id(companyId), id(numberId)) { request.requireIfMatch(it.version) }, response)

    @DeleteMapping("/api/v1/companies/{companyId}/addresses/{addressId}")
    @EolentOperation("partiesCompanyAddressesDelete", ifMatch = true)
    public fun deleteAddress(
        @PathVariable companyId: String,
        @PathVariable addressId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): CompanyResponse = shown(companies.removeAddress(id(companyId), id(addressId)) { request.requireIfMatch(it.version) }, response)

    private fun shown(
        company: Company,
        response: HttpServletResponse,
    ): CompanyResponse {
        response.version(company.version)
        return show(company)
    }
}
