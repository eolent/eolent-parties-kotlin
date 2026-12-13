package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.parties.domain.PartyText
import com.eolentislabs.eolent.parties.domain.Person

/**
 * What a client sends to create a person (PRD P1): the first and the last name are required. [confirmDistinct] confirms that a
 * namesake is a different human (PRD P3) and needs the permission `Parties.People.ConfirmDistinct`.
 */
public data class CreatePerson(
    val firstName: String?,
    val lastName: String?,
    val title: String? = null,
    val email: String? = null,
    val phone: String? = null,
    val language: String? = null,
    val note: String? = null,
    val confirmDistinct: Boolean = false,
)

/** The properties of a person a client can set, before and after a change. */
internal class PersonDraft(
    var firstName: String? = null,
    var lastName: String? = null,
    var title: String? = null,
    var email: String? = null,
    var phone: String? = null,
    var language: String? = null,
    var note: String? = null,
) {
    fun validate() {
        val v = Violations()
        if (v.required("firstName", firstName)) v.tooLong("firstName", firstName, NAME)
        if (v.required("lastName", lastName)) v.tooLong("lastName", lastName, NAME)
        v.tooLong("title", title, TITLE)
        v.tooLong("email", email, CompanyDraft.EMAIL_LENGTH)
        v.check("email", email == null || email!!.contains('@'))
        v.tooLong("phone", phone, CompanyDraft.PHONE_LENGTH)
        v.tooLong("language", language, CompanyDraft.LANGUAGE_LENGTH)
        v.tooLong("note", note, CompanyDraft.NOTE_LENGTH)
        v.tooLong("name", PartyText.nameKey(firstName, lastName), NAME_KEY)
        v.throwIfAny()
    }

    /** Writes the normalised values into [person], and the key of the name. */
    fun applyTo(person: Person) {
        person.firstName = firstName!!.trim()
        person.lastName = lastName!!.trim()
        person.title = PartyText.clean(title)
        person.email = PartyText.email(email)
        person.phone = PartyText.clean(phone)
        person.language = PartyText.clean(language)
        person.note = PartyText.clean(note)
        person.nameKey = PartyText.nameKey(person.firstName, person.lastName)
    }

    companion object {
        const val NAME = 100
        const val TITLE = 50

        /** The key of a name is both names and a space: two names of the longest size make 201. */
        const val NAME_KEY = 255
        val PATCH_NAMES = listOf("firstName", "lastName", "title", "email", "phone", "language", "note", "confirmDistinct")
        val PATCH_BOOLEANS = listOf("confirmDistinct")

        fun from(request: CreatePerson) =
            PersonDraft(request.firstName, request.lastName, request.title, request.email, request.phone, request.language, request.note)

        fun from(
            person: Person,
            patch: MergePatch,
        ) = PersonDraft(
            patch.apply("firstName", person.firstName),
            patch.apply("lastName", person.lastName),
            patch.apply("title", person.title),
            patch.apply("email", person.email),
            patch.apply("phone", person.phone),
            patch.apply("language", person.language),
            patch.apply("note", person.note),
        )
    }
}
