package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.parties.domain.AddressTypes
import com.eolentislabs.eolent.parties.domain.Company
import com.eolentislabs.eolent.parties.domain.CompanyAddress
import com.eolentislabs.eolent.parties.domain.CompanyKinds
import com.eolentislabs.eolent.parties.domain.PartyText
import java.util.Locale
import java.util.UUID

private val COUNTRY = Regex("^[A-Za-z]{2}$")

/**
 * What a client sends to create a company (PRD C1). Only the name and the kind are required; a missing one is null here and reported
 * by the validation.
 */
public data class CreateCompany(
    val name: String?,
    val kind: String?,
    val registrationNumber: String? = null,
    val taxNumber: String? = null,
    val country: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    /** The person who is the same human, only for the kind naturalPerson (PRD C4, C7); linking needs `Parties.People.Read`. */
    val personId: UUID? = null,
    /**
     * The first line of the primary address. When any field of the address is filled, the company gets it as its registered
     * office (PRD C2), and the first line, the city and the country are required.
     */
    val addressLine1: String? = null,
    val addressLine2: String? = null,
    val addressCity: String? = null,
    val addressPostalCode: String? = null,
    val addressRegion: String? = null,
    /** The country of that address, ISO 3166-1 alpha-2; it is not taken from [country]. */
    val addressCountry: String? = null,
    /** The name the company does business under. */
    val tradeName: String? = null,
    /** The tax regime, free text. */
    val taxRegime: String? = null,
    /** The state registration, free text. */
    val stateRegistration: String? = null,
) {
    /** The address a creation request carries, or null when it carries none. */
    internal fun address(): AddressDraft? {
        val fields = listOf(addressLine1, addressLine2, addressCity, addressPostalCode, addressRegion, addressCountry)
        if (fields.all { it.isNullOrBlank() }) return null
        return AddressDraft(
            AddressTypes.REGISTERED_OFFICE,
            addressLine1,
            addressLine2,
            addressCity,
            addressPostalCode,
            addressRegion,
            addressCountry,
        )
    }
}

/** What a client sends to add an address to a company (PRD C2). The first address of a company is primary whatever is sent. */
public data class CreateAddress(
    val type: String?,
    val line1: String?,
    val line2: String? = null,
    val city: String?,
    val postalCode: String? = null,
    val region: String? = null,
    val country: String?,
    val isPrimary: Boolean = false,
)

/** The properties of a company a client can set, before and after a change: one shape for the rules of a creation and of a patch. */
internal class CompanyDraft(
    var name: String? = null,
    var kind: String? = null,
    var registrationNumber: String? = null,
    var taxNumber: String? = null,
    var country: String? = null,
    var email: String? = null,
    var phone: String? = null,
    var language: String? = null,
    var note: String? = null,
    var personId: String? = null,
    var tradeName: String? = null,
    var taxRegime: String? = null,
    var stateRegistration: String? = null,
    /** The address of a creation request; a patch has no such names. */
    val address: AddressDraft? = null,
) {
    fun validate() {
        val v = Violations()
        if (v.required("name", name)) v.tooLong("name", name, NAME_LENGTH)
        if (v.required("kind", kind)) v.check("kind", kind in CompanyKinds.all)
        v.tooLong("registrationNumber", PartyText.number(registrationNumber), NUMBER_LENGTH)
        v.tooLong("taxNumber", PartyText.number(taxNumber), NUMBER_LENGTH)
        v.check("country", country.isNullOrBlank() || COUNTRY.matches(country!!.trim()))
        if (country.isNullOrBlank() && (PartyText.number(registrationNumber) != null || PartyText.number(taxNumber) != null)) {
            v.required("country", country)
        }
        v.tooLong("email", email, EMAIL_LENGTH)
        v.check("email", email == null || email!!.contains('@'))
        v.tooLong("phone", phone, PHONE_LENGTH)
        v.tooLong("language", language, LANGUAGE_LENGTH)
        v.tooLong("note", note, NOTE_LENGTH)
        v.tooLong("tradeName", tradeName, NAME_LENGTH)
        v.tooLong("taxRegime", taxRegime, TAX_REGIME_LENGTH)
        v.tooLong("stateRegistration", stateRegistration, NUMBER_LENGTH)
        val link = personId
        v.check("personId", link == null || parseId(link) != null)
        v.check("personId", link == null || kind == CompanyKinds.NATURAL_PERSON)
        // The rules of an address (C2), each failure on the name the field has in the request of a company.
        address?.collect(v) { "address" + it.replaceFirstChar(Char::uppercaseChar) }
        v.throwIfAny()
    }

    /** Writes the normalised values into [company]. */
    fun applyTo(company: Company) {
        company.name = name!!.trim()
        company.kind = kind!!
        company.registrationNumber = PartyText.number(registrationNumber)
        company.taxNumber = PartyText.number(taxNumber)
        company.country = PartyText.clean(country)?.uppercase(Locale.ROOT)
        company.taxKey = PartyText.taxKey(company.country, company.taxNumber)
        company.email = PartyText.email(email)
        company.phone = PartyText.clean(phone)
        company.language = PartyText.clean(language)
        company.note = PartyText.clean(note)
        company.personId = personId?.let(::parseId)
        company.tradeName = PartyText.clean(tradeName)
        company.taxRegime = PartyText.clean(taxRegime)
        company.stateRegistration = PartyText.clean(stateRegistration)
    }

    companion object {
        const val NAME_LENGTH = 255
        const val NUMBER_LENGTH = 50
        const val EMAIL_LENGTH = 320
        const val PHONE_LENGTH = 50
        const val LANGUAGE_LENGTH = 10
        const val NOTE_LENGTH = 2000
        const val TAX_REGIME_LENGTH = 50
        val PATCH_NAMES =
            listOf(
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
                "tradeName",
                "taxRegime",
                "stateRegistration",
            )

        fun from(request: CreateCompany) =
            CompanyDraft(
                request.name,
                request.kind,
                request.registrationNumber,
                request.taxNumber,
                request.country,
                request.email,
                request.phone,
                request.language,
                request.note,
                request.personId?.toString(),
                request.tradeName,
                request.taxRegime,
                request.stateRegistration,
                request.address(),
            )

        fun from(
            company: Company,
            patch: MergePatch,
        ) = CompanyDraft(
            patch.apply("name", company.name),
            patch.apply("kind", company.kind),
            patch.apply("registrationNumber", company.registrationNumber),
            patch.apply("taxNumber", company.taxNumber),
            patch.apply("country", company.country),
            patch.apply("email", company.email),
            patch.apply("phone", company.phone),
            patch.apply("language", company.language),
            patch.apply("note", company.note),
            patch.apply("personId", company.personId?.toString()),
            patch.apply("tradeName", company.tradeName),
            patch.apply("taxRegime", company.taxRegime),
            patch.apply("stateRegistration", company.stateRegistration),
        )
    }
}

internal fun parseId(text: String): UUID? =
    runCatching { UUID.fromString(text) }.getOrNull()?.takeIf {
        it.toString() ==
            text.lowercase(Locale.ROOT)
    }

/** The properties of an address a client can set. */
internal class AddressDraft(
    var type: String? = null,
    var line1: String? = null,
    var line2: String? = null,
    var city: String? = null,
    var postalCode: String? = null,
    var region: String? = null,
    var country: String? = null,
) {
    fun validate() {
        val v = Violations()
        collect(v) { it }
        v.throwIfAny()
    }

    /** The rules of an address, each failure on the name [at] gives its field. */
    fun collect(
        v: Violations,
        at: (String) -> String,
    ) {
        if (v.required(at("type"), type)) v.check(at("type"), type in AddressTypes.all)
        if (v.required(at("line1"), line1)) v.tooLong(at("line1"), line1, LINE)
        v.tooLong(at("line2"), line2, LINE)
        if (v.required(at("city"), city)) v.tooLong(at("city"), city, CITY)
        v.tooLong(at("postalCode"), postalCode, POSTAL_CODE)
        v.tooLong(at("region"), region, CITY)
        if (v.required(at("country"), country)) v.check(at("country"), COUNTRY.matches(country!!.trim()))
    }

    fun applyTo(address: CompanyAddress) {
        address.type = type!!
        address.line1 = line1!!.trim()
        address.line2 = PartyText.clean(line2)
        address.city = city!!.trim()
        address.postalCode = PartyText.clean(postalCode)
        address.region = PartyText.clean(region)
        address.country = country!!.trim().uppercase(Locale.ROOT)
    }

    companion object {
        const val LINE = 255
        const val CITY = 100
        const val POSTAL_CODE = 20
        val PATCH_NAMES = listOf("type", "line1", "line2", "city", "postalCode", "region", "country", "isPrimary")
        val PATCH_BOOLEANS = listOf("isPrimary")

        fun from(request: CreateAddress) =
            AddressDraft(request.type, request.line1, request.line2, request.city, request.postalCode, request.region, request.country)

        fun from(
            address: CompanyAddress,
            patch: MergePatch,
        ) = AddressDraft(
            patch.apply("type", address.type),
            patch.apply("line1", address.line1),
            patch.apply("line2", address.line2),
            patch.apply("city", address.city),
            patch.apply("postalCode", address.postalCode),
            patch.apply("region", address.region),
            patch.apply("country", address.country),
        )
    }
}
