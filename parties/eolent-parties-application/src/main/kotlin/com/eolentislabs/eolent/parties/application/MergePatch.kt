package com.eolentislabs.eolent.parties.application

import com.eolentislabs.eolent.kernel.errors.PlatformErrors
import com.eolentislabs.eolent.kernel.errors.ValidationException
import com.eolentislabs.eolent.kernel.errors.ValidationItem

/**
 * A JSON Merge Patch of text properties (RFC 7396): a property that is absent is left alone, `null` clears it, text sets
 * it. A value of another type is a validation error naming the property. Properties named in `booleans` are read as
 * `true` or `false` and kept as text.
 */
public class MergePatch private constructor(
    private val values: Map<String, String?>,
    private val problems: List<ValidationItem>,
) {
    public fun has(name: String): Boolean = name in values

    /** The new value of a property the patch names (null clears it). */
    public fun get(name: String): String? = values[name]

    /** The property applied to [current] when the patch names it. */
    public fun apply(
        name: String,
        current: String?,
    ): String? = if (name in values) values[name] else current

    /** Throws when a value had the wrong type. */
    public fun throwIfInvalid() {
        if (problems.isNotEmpty()) throw ValidationException(problems)
    }

    public companion object {
        /** Reads [names] from a parsed JSON object; a body that is not an object is `Eolent.Validation.Malformed`. */
        public fun read(
            body: Any?,
            names: Collection<String>,
            booleans: Collection<String> = emptyList(),
        ): MergePatch {
            if (body !is Map<*, *>) throw ValidationException.of(PlatformErrors.Items.MALFORMED)
            val values = linkedMapOf<String, String?>()
            val problems = mutableListOf<ValidationItem>()
            for (name in names) {
                if (!body.containsKey(name)) continue
                val value = body[name]
                val isBoolean = name in booleans
                when {
                    value == null && !isBoolean -> values[name] = null
                    value is String && !isBoolean -> values[name] = value
                    value is Boolean && isBoolean -> values[name] = value.toString()
                    else -> problems += Refusals.item(PlatformErrors.Items.INVALID, name)
                }
            }
            return MergePatch(values, problems)
        }
    }
}
