package com.eolentislabs.eolent.parties.infrastructure

/** Names the requirement of the hub's PRD a test proves; read by the hub's `scripts/requirements-check.mjs`. */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
@Repeatable
internal annotation class Trait(
    val name: String,
    val value: String,
)
