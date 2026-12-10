package com.eolentislabs.eolent.parties.domain

import java.text.Normalizer
import java.util.Locale

/** The kinds of company (PRD C1). */
public object CompanyKinds {
    /** An organisation with its own registration. */
    public const val LEGAL_ENTITY: String = "legalEntity"

    /** A real person who acts as a legal entity: a sole trader, or a private customer who is invoiced. */
    public const val NATURAL_PERSON: String = "naturalPerson"

    public val all: List<String> = listOf(LEGAL_ENTITY, NATURAL_PERSON)
}

/** The states of a company or a person (PRD section 5). Erasure is a state of its own: `erasedAt` is set and the status is deactivated. */
public object PartyStatuses {
    public const val ACTIVE: String = "active"
    public const val DEACTIVATED: String = "deactivated"
}

/** The types of address (PRD C2). */
public object AddressTypes {
    public const val REGISTERED_OFFICE: String = "registeredOffice"
    public const val POSTAL: String = "postal"
    public const val DELIVERY: String = "delivery"
    public const val OTHER: String = "other"

    public val all: List<String> = listOf(REGISTERED_OFFICE, POSTAL, DELIVERY, OTHER)
}

/** The entity types a legacy identifier can belong to. */
public object LegacyEntityTypes {
    public const val COMPANY: String = "company"
    public const val PERSON: String = "person"
    public const val MEMBERSHIP: String = "membership"
    public const val RELATIONSHIP_NAME: String = "relationshipName"

    public val all: List<String> = listOf(COMPANY, PERSON, MEMBERSHIP, RELATIONSHIP_NAME)
}

/** The relationship names every tenant starts with (PRD R2): the code and its English display name. */
public object StartingRelationshipNames {
    public val all: List<Pair<String, String>> =
        listOf("owner" to "Owner", "director" to "Director", "employee" to "Employee", "contact" to "Contact", "accountant" to "Accountant")
}

/**
 * How the module normalises text for comparison and storage (ERD section 2: the application computes the keys, so no rule depends on
 * a collation).
 */
public object PartyText {
    private val NOT_LETTER_OR_DIGIT = Regex("[^\\p{L}\\p{Nd}]")
    private val MARKS = Regex("\\p{Mn}")

    /** A registration or tax number as it is stored and compared: letters and digits only, upper case. Null for text with none. */
    public fun number(value: String?): String? {
        if (value.isNullOrBlank()) return null
        val kept = value.replace(NOT_LETTER_OR_DIGIT, "").uppercase(Locale.ROOT)
        return kept.ifEmpty { null }
    }

    /** An e-mail address as it is stored and compared: trimmed and lower case. Null when empty. */
    public fun email(value: String?): String? = if (value.isNullOrBlank()) null else value.trim().lowercase(Locale.ROOT)

    /** Text with the empty string turned into null and the ends trimmed. */
    public fun clean(value: String?): String? = if (value.isNullOrBlank()) null else value.trim()

    /**
     * A comparison key for a human name: lower case, accents removed, whitespace collapsed; the words are sorted, so "Jan Nowak" and
     * "Nowak Jan" have the same key (PRD P3, M2a).
     */
    public fun nameKey(
        firstName: String?,
        lastName: String?,
    ): String {
        val words = plain((firstName.orEmpty()) + " " + (lastName.orEmpty())).split(' ').filter { it.isNotEmpty() }
        return words.sorted().joinToString(" ")
    }

    /** The text in lower case with its accents removed: what a name search compares. */
    public fun plain(text: String): String =
        Normalizer
            .normalize(Normalizer.normalize(text, Normalizer.Form.NFD).replace(MARKS, "").lowercase(Locale.ROOT), Normalizer.Form.NFC)
}
