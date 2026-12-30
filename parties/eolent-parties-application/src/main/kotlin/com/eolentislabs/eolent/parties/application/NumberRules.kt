package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.parties.domain.CompanyNumber
import com.eolentislabs.eolent.parties.domain.CompanyNumberTypes
import com.eolentislabs.eolent.parties.domain.PartyText
import java.util.Locale

private val COUNTRY = Regex("^[A-Za-z]{2}$")

/** What a client sends to add a further number to a company (PRD C8). */
public data class CreateCompanyNumber(
    /** `vat`, `tax`, `eori`, `lei`, `gln`, `dataBox` or `other`. */
    val type: String?,
    val value: String?,
    /** ISO 3166-1 alpha-2: required, except for `lei` and `gln`, which have none. */
    val country: String? = null,
    /** What the number is called, only for `other`. */
    val label: String? = null,
)

/** The properties of a further number that a client can set, before and after a change. */
internal class CompanyNumberDraft(
    val type: String?,
    val value: String?,
    val country: String?,
    val label: String?,
) {
    fun validate() {
        val v = Violations()
        if (v.required("type", type)) v.check("type", type in CompanyNumberTypes.all)
        val number = PartyText.number(value)
        if (v.required("value", number)) v.tooLong("value", number, VALUE_LENGTH)
        v.check("country", country == null || COUNTRY.matches(country.trim()))
        if (CompanyNumberTypes.hasCountry(type)) {
            if (country.isNullOrBlank()) v.add(Refusals.item(PlatformErrors.Items.REQUIRED, "country"))
        } else {
            v.check("country", country.isNullOrBlank())
        }
        v.tooLong("label", label, LABEL_LENGTH)
        v.check("label", type == CompanyNumberTypes.OTHER || label.isNullOrBlank())
        v.throwIfAny()
    }

    /** Writes the normalised values and the keys into [number]. */
    fun applyTo(number: CompanyNumber) {
        number.type = type!!
        number.value = PartyText.number(value)!!
        number.country = PartyText.clean(country)?.uppercase(Locale.ROOT)
        number.label = PartyText.clean(label)
        number.valueKey =
            if (number.type == CompanyNumberTypes.VAT) PartyText.taxKey(number.country, number.value)!! else number.value
        number.uniqueScope =
            if (number.type == CompanyNumberTypes.OTHER) null else number.type + ":" + number.country.orEmpty()
    }

    companion object {
        const val VALUE_LENGTH = 50
        const val LABEL_LENGTH = 100
        val PATCH_NAMES = listOf("type", "value", "country", "label")

        fun from(request: CreateCompanyNumber) = CompanyNumberDraft(request.type, request.value, request.country, request.label)

        fun from(
            number: CompanyNumber,
            patch: MergePatch,
        ) = CompanyNumberDraft(
            patch.apply("type", number.type),
            patch.apply("value", number.value),
            patch.apply("country", number.country),
            patch.apply("label", number.label),
        )
    }
}
