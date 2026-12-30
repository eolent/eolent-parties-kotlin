package com.eolentislabs.eolent.parties.api

import com.eolentislabs.eolent.kernel.errors.NotFoundException
import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ProblemLocation
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.parties.application.ListPosition
import com.eolentislabs.eolent.web.api.ListRequest
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

internal fun invalidParameter(name: String) = ValidationException.of(PlatformErrors.Items.INVALID, ProblemLocation.Parameter(name))

// An id that is not a UUID names nothing, like an id of another tenant: the same 404.
internal fun id(text: String): UUID =
    runCatching { UUID.fromString(text) }.getOrNull()?.takeIf { it.toString() == text.lowercase() } ?: throw NotFoundException()

/** Newest first is the only order. */
internal fun requireNewestFirst(request: ListRequest) {
    val sort = request.sort.singleOrNull()
    if (sort == null || sort.property != "createdAt" || !sort.descending) throw invalidParameter("sort")
}

/** `filter[status]`: `active` (the default) or `active,deactivated`; true when deactivated ones are included. */
internal fun includeDeactivated(request: ListRequest): Boolean {
    val statuses = request.equal["status"]?.map { it.toString() } ?: listOf("active")
    val deactivated = "deactivated" in statuses
    if (statuses.any { it != "active" && it != "deactivated" } || (deactivated && "active" !in statuses)) {
        throw invalidParameter("filter[status]")
    }
    return deactivated
}

/** `filter[duplicateTaxNumber]`: `true` keeps the companies whose tax number another company has (PRD C6); `false` by default. */
internal fun duplicateTaxNumber(request: ListRequest): Boolean {
    val flags = request.equal["duplicateTaxNumber"]?.map { it.toString() } ?: listOf("false")
    return flags.singleOrNull()?.toBooleanStrictOrNull() ?: throw invalidParameter("filter[duplicateTaxNumber]")
}

/** The cursor's position: the creation time and the id of the last item of the previous page. */
internal fun position(request: ListRequest): ListPosition? {
    val values = request.after.takeIf { it.isNotEmpty() } ?: return null
    val parsed =
        values.takeIf { it.size == 2 }?.let { (createdAt, id) ->
            runCatching { ListPosition(Instant.parse(createdAt), UUID.fromString(id)) }.getOrNull()
        }
    return parsed ?: throw invalidParameter("cursor")
}

internal fun cursorPosition(
    createdAt: Instant,
    id: UUID,
): List<String> = listOf(createdAt.toString(), id.toString())

/** The day a read is about: today, a day given as yyyy-MM-dd, or the whole history (`all`, answered as null with true). */
internal fun asOf(
    text: String?,
    parameter: String,
): Pair<LocalDate?, Boolean> {
    if (text.isNullOrEmpty()) return null to false
    if (text == "all") return null to true
    return (runCatching { LocalDate.parse(text) }.getOrNull() ?: throw invalidParameter(parameter)) to false
}

internal fun HttpServletResponse.version(version: String) {
    com.eolentislabs.eolent.web.api.Versions
        .setETag(this, version)
}

internal fun HttpServletRequest.requireIfMatch(version: String) {
    com.eolentislabs.eolent.web.api.Versions
        .requireIfMatch(this, version)
}

/** A property of the body that has the wrong shape. */
internal fun invalidBody(field: String): Nothing =
    throw ValidationException.of(PlatformErrors.Items.INVALID, ProblemLocation.Pointer("/$field"))
