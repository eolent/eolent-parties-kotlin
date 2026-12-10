package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.parties.application.CreateMembership
import com.eolentislabs.eolent.parties.application.CreateRelationshipName
import com.eolentislabs.eolent.parties.application.EndMembership
import com.eolentislabs.eolent.parties.application.MembershipFilter
import com.eolentislabs.eolent.parties.application.MembershipService
import com.eolentislabs.eolent.parties.application.RelationshipNameService
import com.eolentislabs.eolent.parties.domain.Membership
import com.eolentislabs.eolent.parties.domain.RelationshipName
import com.eolentislabs.eolent.web.api.EolentList
import com.eolentislabs.eolent.web.api.ListCursors
import com.eolentislabs.eolent.web.api.ListFilter
import com.eolentislabs.eolent.web.api.ListFilterType
import com.eolentislabs.eolent.web.api.ListPage
import com.eolentislabs.eolent.web.api.ListRequest
import com.eolentislabs.eolent.web.api.page
import com.eolentislabs.eolent.web.security.EolentOperation
import com.fasterxml.jackson.annotation.JsonProperty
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
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import io.swagger.v3.oas.annotations.parameters.RequestBody as SwaggerRequestBody

/** A membership, as the API shows it. */
public data class MembershipResponse(
    val id: UUID,
    val companyId: UUID,
    val personId: UUID,
    val relationshipNameId: UUID,
    val position: String?,
    val validFrom: LocalDate,
    val validTo: LocalDate?,
    val reportsToMembershipId: UUID?,
    /** Whether the membership is in force today. */
    @get:JsonProperty("isCurrent")
    @param:JsonProperty("isCurrent")
    val isCurrent: Boolean,
    val version: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

/** A set of memberships that is not paged: a hierarchy, the direct reports, the chain of managers. */
public data class MembershipSetResponse(
    val items: List<MembershipResponse>,
)

/** A relationship name, as the API shows it. */
public data class RelationshipNameResponse(
    val id: UUID,
    val code: String,
    @get:JsonProperty("isActive")
    @param:JsonProperty("isActive")
    val isActive: Boolean,
    val texts: Map<String, String>,
    val version: String,
    val createdAt: Instant,
    val updatedAt: Instant,
)

public data class RelationshipNameListResponse(
    val items: List<RelationshipNameResponse>,
)

/** The body of `partiesMembershipsUpdate` (JSON Merge Patch). */
public data class UpdateMembershipBody(
    val position: String? = null,
    val validFrom: LocalDate? = null,
    val reportsToMembershipId: UUID? = null,
)

/** The body of `partiesRelationshipNamesUpdate`: a language to its display name, null removes the language. */
public data class UpdateRelationshipNameBody(
    val texts: Map<String, String?>? = null,
)

private fun showName(n: RelationshipName) =
    RelationshipNameResponse(n.id, n.code, n.isActive, n.texts.toSortedMap(), n.version, n.createdAt, n.updatedAt)

/**
 * The membership and relationship-name operations of the manifest (`partiesMemberships*`, `partiesRelationshipNames*`,
 * `partiesCompaniesHierarchy`).
 */
@RestController
public class MembershipsController(
    private val memberships: MembershipService,
    private val names: RelationshipNameService,
    private val cursors: ListCursors,
) {
    private fun show(m: Membership) =
        MembershipResponse(
            m.id,
            m.companyId,
            m.personId,
            m.relationshipNameId,
            m.position,
            m.validFrom,
            m.validTo,
            m.reportsToMembershipId,
            m.isCurrentOn(memberships.today()),
            m.version,
            m.createdAt,
            m.updatedAt,
        )

    private fun shown(
        membership: Membership,
        response: HttpServletResponse,
    ): MembershipResponse {
        response.version(membership.version)
        return show(membership)
    }

    private fun set(found: List<Membership>) = MembershipSetResponse(found.map(::show))

    @GetMapping("/api/v1/memberships")
    @EolentOperation("partiesMembershipsList")
    @EolentList(
        filters = [
            ListFilter("companyId", ListFilterType.UUID), ListFilter("personId", ListFilterType.UUID),
            ListFilter("relationshipNameId", ListFilterType.UUID), ListFilter("asOf"),
        ],
        sortable = ["createdAt"],
        defaultSort = "-createdAt",
    )
    public fun list(request: ListRequest): ListPage<MembershipResponse> {
        requireNewestFirst(request)

        fun one(name: String): UUID? = request.equal[name]?.singleOrNull() as? UUID
        val (day, history) = asOf(request.equal["asOf"]?.singleOrNull()?.toString(), "filter[asOf]")
        // No day means today; "all" is the whole history.
        val filter =
            MembershipFilter(
                one("companyId"),
                one("personId"),
                one("relationshipNameId"),
                if (history) {
                    null
                } else {
                    day
                        ?: memberships.today()
                },
            )
        val total = if (request.includeTotal) memberships.count(filter) else null
        val page = memberships.list(request.limit, position(request), filter)
        return cursors.page(page.items.map(::show), request, page.hasMore, { cursorPosition(it.createdAt, it.id) }, total)
    }

    @PostMapping("/api/v1/memberships")
    @EolentOperation("partiesMembershipsCreate", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun create(
        @RequestBody body: CreateMembership,
        response: HttpServletResponse,
    ): MembershipResponse {
        val membership = memberships.create(body)
        response.setHeader("Location", "/api/v1/memberships/${membership.id}")
        return shown(membership, response)
    }

    @GetMapping("/api/v1/memberships/{membershipId}")
    @EolentOperation("partiesMembershipsGet")
    public fun get(
        @PathVariable membershipId: String,
        response: HttpServletResponse,
    ): MembershipResponse = shown(memberships.getRequired(id(membershipId)), response)

    @PatchMapping("/api/v1/memberships/{membershipId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentOperation("partiesMembershipsUpdate", ifMatch = true)
    public fun update(
        @PathVariable membershipId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdateMembershipBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): MembershipResponse = shown(memberships.update(id(membershipId), patch) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/memberships/{membershipId}/end")
    @EolentOperation("partiesMembershipsEnd", ifMatch = true)
    public fun end(
        @PathVariable membershipId: String,
        @RequestBody body: EndMembership,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): MembershipResponse = shown(memberships.end(id(membershipId), body) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/memberships/{membershipId}/reopen")
    @EolentOperation("partiesMembershipsReopen", ifMatch = true)
    public fun reopen(
        @PathVariable membershipId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): MembershipResponse = shown(memberships.reopen(id(membershipId)) { request.requireIfMatch(it.version) }, response)

    @GetMapping("/api/v1/memberships/{membershipId}/direct-reports")
    @EolentOperation("partiesMembershipsDirectReports")
    public fun directReports(
        @PathVariable membershipId: String,
        request: HttpServletRequest,
    ): MembershipSetResponse {
        val membership = memberships.getRequired(id(membershipId))
        val (day, history) = asOf(request.getParameter("filter[asOf]"), "filter[asOf]")
        return set(memberships.directReports(membership, day, history))
    }

    @GetMapping("/api/v1/memberships/{membershipId}/managers")
    @EolentOperation("partiesMembershipsManagers")
    public fun managers(
        @PathVariable membershipId: String,
    ): MembershipSetResponse = set(memberships.managerChain(memberships.getRequired(id(membershipId))))

    @GetMapping("/api/v1/companies/{companyId}/hierarchy")
    @EolentOperation("partiesCompaniesHierarchy")
    public fun hierarchy(
        @PathVariable companyId: String,
        @RequestParam(required = false) asOf: String?,
    ): MembershipSetResponse {
        val (day, history) = asOf(asOf, "asOf")
        return set(memberships.hierarchy(id(companyId), day, history))
    }

    @GetMapping("/api/v1/relationship-names")
    @EolentOperation("partiesRelationshipNamesList")
    public fun listNames(
        @RequestParam(required = false) includeDeactivated: String?,
    ): RelationshipNameListResponse = RelationshipNameListResponse(names.list(includeDeactivated.toBoolean()).map(::showName))

    @PostMapping("/api/v1/relationship-names/starting-set")
    @EolentOperation("partiesRelationshipNamesSeed")
    public fun seed(): RelationshipNameListResponse = RelationshipNameListResponse(names.seed().map(::showName))

    @PostMapping("/api/v1/relationship-names")
    @EolentOperation("partiesRelationshipNamesCreate", idempotent = true)
    @ResponseStatus(HttpStatus.CREATED)
    public fun createName(
        @RequestBody body: CreateRelationshipName,
        response: HttpServletResponse,
    ): RelationshipNameResponse {
        val name = names.create(body)
        response.setHeader("Location", "/api/v1/relationship-names/${name.id}")
        return shownName(name, response)
    }

    @GetMapping("/api/v1/relationship-names/{relationshipNameId}")
    @EolentOperation("partiesRelationshipNamesGet")
    public fun getName(
        @PathVariable relationshipNameId: String,
        response: HttpServletResponse,
    ): RelationshipNameResponse = shownName(names.getRequired(id(relationshipNameId)), response)

    @PatchMapping("/api/v1/relationship-names/{relationshipNameId}", consumes = ["application/merge-patch+json", "application/json"])
    @EolentOperation("partiesRelationshipNamesUpdate", ifMatch = true)
    public fun renameName(
        @PathVariable relationshipNameId: String,
        @SwaggerRequestBody(content = [Content(schema = Schema(implementation = UpdateRelationshipNameBody::class))])
        @RequestBody patch: Map<String, Any?>,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): RelationshipNameResponse {
        val texts = patch["texts"] as? Map<*, *> ?: invalidBody("texts")
        val map =
            texts.entries.associate { (language, text) ->
                (language as? String ?: invalidBody("texts")) to (text as? String ?: text?.let { invalidBody("texts") })
            }
        return shownName(names.rename(id(relationshipNameId), map) { request.requireIfMatch(it.version) }, response)
    }

    @PostMapping("/api/v1/relationship-names/{relationshipNameId}/deactivate")
    @EolentOperation("partiesRelationshipNamesDeactivate", ifMatch = true)
    public fun deactivateName(
        @PathVariable relationshipNameId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): RelationshipNameResponse = shownName(names.deactivate(id(relationshipNameId)) { request.requireIfMatch(it.version) }, response)

    @PostMapping("/api/v1/relationship-names/{relationshipNameId}/reactivate")
    @EolentOperation("partiesRelationshipNamesReactivate", ifMatch = true)
    public fun reactivateName(
        @PathVariable relationshipNameId: String,
        request: HttpServletRequest,
        response: HttpServletResponse,
    ): RelationshipNameResponse = shownName(names.reactivate(id(relationshipNameId)) { request.requireIfMatch(it.version) }, response)

    private fun shownName(
        name: RelationshipName,
        response: HttpServletResponse,
    ): RelationshipNameResponse {
        response.version(name.version)
        return showName(name)
    }
}
