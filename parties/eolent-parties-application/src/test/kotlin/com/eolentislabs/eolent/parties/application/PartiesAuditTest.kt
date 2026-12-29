package com.eolentislabs.eolent.parties.application

import tools.jackson.databind.json.JsonMapper
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class PartiesAuditTest {
    // The requirement is D3: a property added to one of the two lists and not to the other would reach the append-only log.
    @Test
    fun `the audit keeps back what the manifest calls sensitive`() {
        val manifest = File("../eolent-parties-api/src/main/resources/META-INF/eolent/modules/parties/module.json")
        val declared =
            JsonMapper().readTree(manifest).get("entities").values().filter { it.has("sensitiveProperties") }.associate { entity ->
                entity.get("name").stringValue() to entity.get("sensitiveProperties").values().map { it.stringValue() }
            }
        assertEquals<Map<String, List<String>>>(declared, PartiesAudit.SENSITIVE)
    }
}
