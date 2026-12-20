package bayern.kickner.argos.config

import bayern.kickner.argos.ResultOf2
import bayern.kickner.argos.notify.PLACEHOLDERS
import bayern.kickner.argos.notify.placeholdersIn
import bayern.kickner.argos.notify.renderTemplate
import io.ktor.http.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream

/** The `config=` value that reads the config from standard input, as systemd's `StandardInput=file:` hands it over. */
const val CONFIG_FROM_STDIN = "-"

/** Longest interval and timeout: one day. */
private const val MAX_SECONDS = 86_400L

/** Hostnames and IP addresses. Must not start with '-', the host becomes an argument of `ping`. */
private val hostPattern = Regex("[A-Za-z0-9:][A-Za-z0-9._:%-]{0,253}")

private val urlPattern = Regex("https?://[^\\s/]\\S*", RegexOption.IGNORE_CASE)

/** `host:port` or `[IPv6]:port`. */
private val tcpPattern = Regex("""(?:\[([^\[\]]+)]|([^:\[\]]+)):(\d{1,5})""")

/** The file as written by the user. [toAppConfig] turns it into an [AppConfig]. */
@Serializable
private data class ConfigFile(
    val title: String = "Service Status",
    val host: String = "127.0.0.1",
    val port: Int = 8081,
    val dataDir: String = "data",
    val failuresBeforeAlert: Int = 3,
    val monitors: List<MonitorEntry> = emptyList(),
    val webhooks: List<WebhookConfig> = emptyList()
)

/** One monitor in the file: exactly one of [http], [tcp] and [ping] names the target. */
@Serializable
private data class MonitorEntry(
    val name: String,
    val http: String? = null,
    val tcp: String? = null,
    val ping: String? = null,
    val status: List<Int>? = null,
    val contains: String? = null,
    val headers: Map<String, String>? = null,
    val intervalSeconds: Long = 60,
    val timeoutSeconds: Long = 10,
    val public: Boolean = true
)

/**
 * Loads the config file at [path], or reads it from [stdin] when [path] is [CONFIG_FROM_STDIN].
 *
 * Validation is strict: whatever could crash a check or silently swallow an alert is an error. All issues are
 * collected into one message. Secrets never appear in it.
 *
 * @return the config, or a human-readable failure message.
 */
fun loadConfig(path: String, stdin: InputStream = System.`in`): ResultOf2<AppConfig, String> {
    val fromStdin = path == CONFIG_FROM_STDIN
    val source = if (fromStdin) "on standard input" else File(path).absolutePath
    val text = runCatching { if (fromStdin) stdin.readBytes().decodeToString() else File(path).readText() }
        .getOrElse { return ResultOf2.Failure("Config $source could not be read: ${it.message}") }

    return when (val result = parseConfig(text)) {
        is ResultOf2.Success -> result
        is ResultOf2.Failure -> ResultOf2.Failure("Config $source is invalid:\n" + result.value.joinToString("\n") { "- $it" })
    }
}

/** Parses and validates config [text]. A failure holds every issue found. */
fun parseConfig(text: String): ResultOf2<AppConfig, List<String>> {
    // The strict default of Json also rejects unknown fields, so a typo never falls back to a default silently
    val file = runCatching { Json.decodeFromString<ConfigFile>(text) }
        .getOrElse { return ResultOf2.Failure(listOf(sanitize(it.message))) }

    val issues = mutableListOf<String>()
    val config = file.toAppConfig(issues)
    return if (issues.isEmpty()) ResultOf2.Success(config) else ResultOf2.Failure(issues)
}

/**
 * Keeps only the first line of a kotlinx.serialization message: the following lines are either a developer hint or
 * the document itself, which holds secrets.
 */
private fun sanitize(message: String?): String =
    message?.substringBefore("JSON input")?.lineSequence()?.first()?.trim()?.ifEmpty { null } ?: "not a valid JSON document"

private fun ConfigFile.toAppConfig(issues: MutableList<String>): AppConfig {
    if (host.isBlank()) issues += "host must not be blank"
    if (port !in 1..65535) issues += "port must be between 1 and 65535"
    if (dataDir.isBlank()) issues += "dataDir must not be blank"
    if (failuresBeforeAlert < 1) issues += "failuresBeforeAlert must be at least 1"
    if (monitors.isEmpty()) issues += "monitors must not be empty"

    val duplicates = monitors.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    duplicates.forEach { issues += "Monitor '$it': the name is used more than once" }

    webhooks.forEachIndexed { index, webhook -> validateWebhook("Webhook ${index + 1}", webhook, issues) }

    return AppConfig(title, host, port, dataDir, failuresBeforeAlert, monitors.mapNotNull { it.toMonitor(issues) }, webhooks)
}

private fun MonitorEntry.toMonitor(issues: MutableList<String>): Monitor? {
    val owner = "Monitor '$name'"
    if (name.isBlank()) issues += "$owner: name must not be blank"
    if (intervalSeconds !in 1..MAX_SECONDS) issues += "$owner: intervalSeconds must be between 1 and $MAX_SECONDS"
    if (timeoutSeconds < 1) issues += "$owner: timeoutSeconds must be at least 1"
    if (timeoutSeconds >= intervalSeconds) issues += "$owner: timeoutSeconds ($timeoutSeconds) must be smaller than intervalSeconds ($intervalSeconds)"

    val httpOnlyFields = status != null || contains != null || headers != null
    if (http == null && httpOnlyFields) issues += "$owner: status, contains and headers only work with http"

    val targets = listOfNotNull(http, tcp, ping)
    if (targets.size != 1) {
        issues += "$owner: needs exactly one of http, tcp or ping"
        return null
    }
    val check = when {
        http != null -> httpCheck(owner, http, issues)
        tcp != null -> tcpCheck(owner, tcp, issues)
        else -> pingCheck(owner, targets.single(), issues)
    }
    return check?.let { Monitor(name, it, intervalSeconds, timeoutSeconds, public) }
}

private fun MonitorEntry.httpCheck(owner: String, url: String, issues: MutableList<String>): Check {
    val codes = status ?: listOf(200)
    validateUrl("$owner: http", url, issues)
    validateHeaders(owner, headers.orEmpty(), issues)
    if (codes.isEmpty()) issues += "$owner: status must not be empty"
    val badCodes = codes.filterNot { it in 100..599 }
    if (badCodes.isNotEmpty()) issues += "$owner: status $badCodes must be between 100 and 599"
    if (contains?.isBlank() == true) issues += "$owner: contains must not be blank"
    return HttpCheck(url, codes, contains, headers.orEmpty())
}

private fun tcpCheck(owner: String, target: String, issues: MutableList<String>): Check? {
    val match = tcpPattern.matchEntire(target)
    if (match == null) {
        issues += "$owner: tcp '$target' must look like host:port or [IPv6]:port"
        return null
    }
    val host = match.groupValues[1].ifEmpty { match.groupValues[2] }
    val port = match.groupValues[3].toInt()
    if (hostPattern.matches(host).not()) issues += "$owner: '$host' is not a hostname or IP address"
    if (port !in 1..65535) issues += "$owner: port $port must be between 1 and 65535"
    return TcpCheck(host, port)
}

private fun pingCheck(owner: String, host: String, issues: MutableList<String>): Check {
    if (hostPattern.matches(host).not()) issues += "$owner: ping '$host' is not a hostname or IP address"
    return PingCheck(host)
}

private fun validateWebhook(owner: String, webhook: WebhookConfig, issues: MutableList<String>) {
    validateUrl("$owner: url", webhook.url, issues)
    validateHeaders(owner, webhook.headers, issues)

    val unknown = placeholdersIn(webhook.body) - PLACEHOLDERS
    if (unknown.isNotEmpty()) issues += "$owner: unknown placeholders $unknown in body, known are $PLACEHOLDERS"

    // A broken template would otherwise only show when an alert is due. The comma catches placeholders without quotes,
    // the parser accepts a single bare word
    val sample = renderTemplate(webhook.body, PLACEHOLDERS.associateWith { "a, b" }, escapeJson = true)
    val brokenJson = webhook.isJson && runCatching { Json.parseToJsonElement(sample) }.isFailure
    if (brokenJson) issues += "$owner: body is not valid JSON (set the header Content-Type to send something else)"
}

/** The URL itself is not part of the message, it may carry a token. */
private fun validateUrl(owner: String, url: String, issues: MutableList<String>) {
    val valid = urlPattern.matches(url) && runCatching { Url(url) }.isSuccess
    if (valid.not()) issues += "$owner must be an http:// or https:// URL without spaces"
}

private fun validateHeaders(owner: String, headers: Map<String, String>, issues: MutableList<String>) {
    headers.forEach { (name, value) ->
        val valid = name.isNotEmpty() && runCatching {
            HttpHeaders.checkHeaderName(name)
            HttpHeaders.checkHeaderValue(value)
        }.isSuccess
        if (valid.not()) issues += "$owner: header '$name' has an invalid name or value"
    }
    val contentType = headers.entries.firstOrNull { it.key.equals(HttpHeaders.ContentType, ignoreCase = true) }?.value
    if (contentType != null && runCatching { ContentType.parse(contentType) }.isFailure) issues += "$owner: the header Content-Type is invalid"
}
