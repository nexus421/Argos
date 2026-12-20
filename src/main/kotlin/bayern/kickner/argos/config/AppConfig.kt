package bayern.kickner.argos.config

import io.ktor.http.*
import kotlinx.serialization.Serializable

/**
 * The validated configuration Argos runs with. Only [parseConfig] creates it, so every value in here is usable.
 *
 * @property title Heading of the status page.
 * @property failuresBeforeAlert Failed checks in a row that make a monitor DOWN.
 * @property dataDir Directory of `state.json`.
 */
data class AppConfig(
    val title: String,
    val host: String,
    val port: Int,
    val dataDir: String,
    val failuresBeforeAlert: Int,
    val monitors: List<Monitor>,
    val webhooks: List<WebhookConfig>
)

/**
 * One monitored service.
 *
 * @property name Display name and key of the history, unique.
 * @property intervalSeconds Pause between two checks.
 * @property timeoutSeconds Time limit of one check, name resolution included.
 * @property public Whether the status page shows the monitor. Alerts are sent either way.
 */
data class Monitor(
    val name: String,
    val check: Check,
    val intervalSeconds: Long,
    val timeoutSeconds: Long,
    val public: Boolean
)

/** What a monitor checks. */
sealed interface Check

/**
 * GET on [url], redirects are not followed.
 *
 * @property status Accepted status codes.
 * @property contains Text the body has to contain, upper and lower case do not matter. `null` ignores the body.
 */
data class HttpCheck(
    val url: String,
    val status: List<Int> = listOf(200),
    val contains: String? = null,
    val headers: Map<String, String> = emptyMap()
) : Check

/** Opens a TCP connection to [port] on [host]. */
data class TcpCheck(val host: String, val port: Int) : Check

/** One ICMP echo request to [host]. */
data class PingCheck(val host: String) : Check

/** Body sent when a webhook has no template: exactly what KNot expects. */
const val KNOT_BODY = """{"subject": "{{subject}}", "body": "{{body}}"}"""

/**
 * A webhook that receives every alert.
 *
 * @property headers Extra request headers, for example KNot's `X-API-Key`.
 * @property body Template with `{{subject}}`, `{{body}}`, `{{status}}` and `{{monitor}}`.
 */
@Serializable
data class WebhookConfig(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String = KNOT_BODY
) {
    /** The configured `Content-Type`, JSON when there is none. */
    val contentType: String
        get() = headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }?.value ?: "application/json"

    /** Whether values have to be escaped as JSON. */
    val isJson: Boolean get() = contentType.trim().startsWith("application/json", ignoreCase = true)
}
