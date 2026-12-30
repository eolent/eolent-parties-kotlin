package com.eolentislabs.eolent.parties.infrastructure

import kotlin.reflect.KClass

/** The JPA classes of the records a load writes: what a load writer names as its record type. */
public object PartiesRecordTypes {
    public val company: KClass<*> = CompanyRow::class
    public val companyAddress: KClass<*> = AddressRow::class
    public val person: KClass<*> = PersonRow::class
    public val relationshipName: KClass<*> = RelationshipNameRow::class
    public val membership: KClass<*> = MembershipRow::class
}
