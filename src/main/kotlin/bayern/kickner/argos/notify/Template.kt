package bayern.kickner.argos.notify

import kotlinx.serialization.json.JsonPrimitive

private val placeholderPattern = Regex("""\{\{(\w+)}}""")

/** What a webhook body can contain as `{{name}}`. */
val PLACEHOLDERS: Set<String> = setOf("subject", "body", "status", "monitor")

/** Everything, also misspelled or with spaces. */
private val anyBracesPattern = Regex("""\{\{([^{}]*)}}""")

/** What stands between `{{` and `}}` in [template], known or not. */
fun placeholdersIn(template: String): Set<String> = anyBracesPattern.findAll(template).map { it.groupValues[1] }.toSet()

/**
 * Replaces every `{{name}}` in [template] with its value. Each placeholder is resolved once in a single pass, so a
 * value that itself contains `{{...}}` (error texts partly come from the network) is never expanded again.
 *
 * @param escapeJson Whether values are escaped as JSON string content.
 */
fun renderTemplate(template: String, values: Map<String, String>, escapeJson: Boolean): String =
    placeholderPattern.replace(template) { match ->
        val value = values[match.groupValues[1]] ?: return@replace match.value
        if (escapeJson) jsonEscape(value) else value
    }

/** Escapes [value] so it can stand between the quotes of a JSON string. */
fun jsonEscape(value: String): String = JsonPrimitive(value).toString().removeSurrounding("\"")
