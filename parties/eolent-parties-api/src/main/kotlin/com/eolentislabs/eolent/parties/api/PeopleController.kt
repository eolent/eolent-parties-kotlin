package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.parties.application.CreatePerson
import com.eolentislabs.eolent.parties.application.ErasureService
import com.eolentislabs.eolent.parties.application.PersonService
import com.eolentislabs.eolent.parties.contracts.MembershipLookup
import com.eolentislabs.eolent.parties.domain.Person
import com.eolentislabs.eolent.web.api.EolentList
import com.eolentislabs.eolent.web.api.EolentWarns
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

/** A person, as the API shows it. */
public data class PersonResponse(
    val id: UUID,
    val firstName: String,
    val lastName: String,
    val title: String?,
    val email: String?,
    val phone: String?,
    val language: String?,
    val note: String?,
    val status: String,
    @get:JsonProperty("isErased")
    @param:JsonProperty("isErased")
    val isErased: Boolean,
    /** The company of kind naturalPerson that is the same human, if any. */
    val linkedCompanyId: UUID?,
    /** The companies the person is a member of today. */
    val companyIds: List<UUID>,
    val version: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** The body of `partiesPeopleCreate`: the first and the last name are required; `confirmDistinct` is false when absent. */
public data class CreatePersonBody(
    val firstName: String?,
    val lastName: String?,
    val title: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    @param:JsonSetter(nulls = Nulls.AS_EMPTY)
    val confirmDistinct: Boolean = false,
)

/** The body of `partiesPeopleUpdate` (JSON Merge Patch): only what it names changes; `confirmDistinct` true confirms a namesake. */
public data class UpdatePersonBody(
    val firstName: String? = null,
    val lastName: String? = null,
    val title: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    val confirmDistinct: Boolean? = null,
)

private fun show(
    p: Person,
    linkedCompanyId: UUID? = null,
    companyIds: List<UUID> = emptyList(),
) = PersonResponse(
    p.id,
    p.firstName,
    p.lastName,
    p.title,
    p.email,
    p.phone,
    p.language,
    p.note,
    p.status,
    p.isErased,
    linkedCompanyId,
    companyIds,
    p.version,
    p.createdAt,
    p.updatedAt,
)

/** The people operations of the manifest (`partiesPeople*`). */
@RestController
public class PeopleController(
    private val people: PersonService,
    private val erasure: ErasureService,
    private val memberships: MembershipLookup,
    private val cursors: ListCursors,
) {
    private fun companiesOf(personId: UUID): List<UUID> = memberships.getForPerson(personId).map { it.companyId }.distinct()

    // A list or search item carries what a single person carries: the linked company (one query for the page)
    // and the companies of today (one lookup per person).
    private fun showAll(found: List<Person>): List<PersonResponse> {
        val linked = people.findLinkedCompanies(found.map { it.id })
        return found.map { show(it, linked[it.id], companiesOf(it.id)) }
    }

    @GetMapping("/api/v1/people")
    @EolentOperation("partiesPeopleList")
    @EolentList(filters = [ListFilter("status")], sortable = ["createdAt"], defaultSort = "-createdAt", searchable = true)
    public fun list(request: ListRequest): ListPage<PersonResponse> {
        requireNewestFirst(request)
        val deactivated = includeDeactivated(request)
        request.search?.let { text ->
            val found = people.searchPeople(text, request.limit, deactivated)
            return ListPage(showAll(found), null, null)
        }
        val total = if (request.includeTotal) people.count(deactivated) else null
        val page = people.list(request.limit, position(request), deactivated)
        return cursors.page(showAll(page.items), request, page.hasMore, { cursorPosition(it.createdAt, it.id) }, total)
    }

    @PostMapping("/api/v1/people")
    @EolentWarns
    @EolentOperation("partiesPeopleCreate", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun create(
        @RequestBody body: CreatePersonBody,
        response: HttpServletResponse,
    ): PersonResponse {
        val person =
            people.create(
                CreatePerson(
                    body.firstName,
                    body.lastName,
                    body.title,
                    body.email,
                    body.phone,
                    body.language,
                    body.note,
                    body.confirmDistinct,
                ),
            )
        response.setHeader("Location", "/api/v1/people/${person.id}")
        response.version(person.version)
        return show(person)
    }

    @GetMapping("/api/v1/people/{personId}")
    @EolentOperation("partiesPeopleGet")
    public fun get(
        @PathVariable personId: String,
        response: HttpServletResponse,
    ): PersonResponse {
        val person = people.getRequired(id(personId))
        response.version(person.version)
        return show(person, people.findLinkedCompany(person.id), companiesOf(person.id))
    }

    @PatchMapping("/api/v1/people/{personId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentWarns
    @EolentOperation("partiesPeopleUpdate", ifMatch = true)
    public fun update(
        @PathVariable personId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdatePersonBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PersonResponse = linked(people.update(id(personId), patch) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/people/{personId}/deactivate")
    @EolentOperation("partiesPeopleDeactivate", ifMatch = true)
    public fun deactivate(
        @PathVariable personId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PersonResponse = linked(people.deactivate(id(personId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/people/{personId}/reactivate")
    @EolentOperation("partiesPeopleReactivate", ifMatch = true)
    public fun reactivate(
        @PathVariable personId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PersonResponse = linked(people.reactivate(id(personId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/people/{personId}/erase")
    @EolentOperation("partiesPeopleErase", idempotent = true, ifMatch = true)
    public fun erase(
        @PathVariable personId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): PersonResponse {
        val person = erasure.erasePerson(id(personId)) { request.requireIfMatch(it.version) }
        response.version(person.version)
        return show(person, people.findLinkedCompany(person.id), companiesOf(person.id))
    }

    // The answer of a change carries what a single person carries, so a client can replace what it holds with it.
    private fun linked(
        person: Person,
        response: HttpServletResponse,
    ): PersonResponse {
        response.version(person.version)
        return show(person, people.findLinkedCompany(person.id), companiesOf(person.id))
    }
}
