package com.eolentislabs.eolent.parties.domain

import java.time.Instant
import java.util.UUID

/** The types of a further number of a company (PRD C8). */
public object CompanyNumberTypes {
    /** A VAT registration in another country; compared with every tax number (C6). */
    public const val VAT: String = "vat"

    /** A domestic tax number that is not the VAT number. */
    public const val TAX: String = "tax"

    /** The EORI number. */
    public const val EORI: String = "eori"

    /** The Legal Entity Identifier; it has no country. */
    public const val LEI: String = "lei"

    /** The Global Location Number; it has no country. */
    public const val GLN: String = "gln"

    /** A data box. */
    public const val DATA_BOX: String = "dataBox"

    /** Anything else, named by its label. A company may have several, and they are not unique. */
    public const val OTHER: String = "other"

    public val all: List<String> = listOf(VAT, TAX, EORI, LEI, GLN, DATA_BOX, OTHER)

    /** Whether a number of this type is issued by a country. */
    public fun hasCountry(type: String?): Boolean = type != LEI && type != GLN
}

/** A further registration number of a company (PRD C8), besides its registration number and its tax number. */
public class CompanyNumber(
    public val id: UUID,
    public val companyId: UUID,
    public val createdAt: Instant,
) {
    /** See [CompanyNumberTypes]. */
    public var type: String = CompanyNumberTypes.OTHER

    /** The number, stored without spaces and separators ([PartyText.number]). */
    public var value: String = ""

    /** The comparison form: the value, or for [CompanyNumberTypes.VAT] the comparison form of a tax number (C6). Internal. */
    public var valueKey: String = ""

    /** ISO 3166-1 alpha-2; null for the types that have none. */
    public var country: String? = null

    /** What a number of type [CompanyNumberTypes.OTHER] is called. */
    public var label: String? = null

    /**
     * The type and the country as one text, and null for [CompanyNumberTypes.OTHER]: what the unique indexes are built
     * on. A null is never equal to another null in a unique index, so the rule would not hold for a number without a
     * country if the index used the country column.
     */
    public var uniqueScope: String? = null
}
