package bayern.kickner.argos.notify

import bayern.kickner.argos.config.WebhookConfig
import bayern.kickner.argos.rethrowCancellation
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.http.content.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

private const val TAG = "Notifier"

/** Pauses between attempts: four tries spread over about 100 s ride out a short hiccup. */
val DEFAULT_RETRY_DELAYS_MILLIS: List<Long> = listOf(10_000L, 30_000L, 60_000L)

/**
 * Upper bound of one attempt. Generous on purpose: KNot sends the mail inside the request and may need about 50 s with
 * a slow SMTP server. A shorter limit would repeat a delivery that still succeeds and send the mail twice.
 */
const val WEBHOOK_TIMEOUT_MILLIS = 60_000L

/**
 * One message for the webhooks.
 *
 * @property status `DOWN`, `UP` or `SYSTEM`.
 * @property monitor Name of the monitor, `Argos` for messages about Argos itself.
 */
data class Alert(val status: String, val monitor: String, val subject: String, val body: String)

/**
 * Sends every [Alert] to all webhooks, each on its own with up to four attempts. A webhook that still fails is logged
 * and given up, alerts are not stored or sent again later.
 *
 * One webhook gets its alerts strictly in order: the next one waits until the previous one is delivered or given up.
 * Otherwise a DOWN that is being retried could arrive after the UP that followed it.
 *
 * @param scope Scope of the deliveries, separate from the checks so a shutdown can wait for them.
 */
class Notifier(
    private val webhooks: List<WebhookConfig>,
    private val httpClient: HttpClient,
    private val scope: CoroutineScope,
    private val retryDelaysMillis: List<Long> = DEFAULT_RETRY_DELAYS_MILLIS,
    private val timeoutMillis: Long = WEBHOOK_TIMEOUT_MILLIS
) {
    private val failing = ConcurrentHashMap.newKeySet<Int>()

    /** One per webhook. A [Mutex] is fair, whoever waits first is served first. */
    private val queues = webhooks.map { Mutex() }

    /** True while the last delivery to at least one webhook failed for good. */
    val isFailing: Boolean get() = failing.isNotEmpty()

    /** Starts the delivery of [alert] and returns at once. */
    fun send(alert: Alert) {
        webhooks.forEachIndexed { index, webhook ->
            // UNDISPATCHED: the place in the queue is taken right here, in the order of the calls
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                queues[index].withLock {
                    val delivered = deliver("Webhook ${index + 1} (${Url(webhook.url).host})", webhook, alert)
                    if (delivered) failing -= index else failing += index
                }
            }
        }
    }

    private suspend fun deliver(name: String, webhook: WebhookConfig, alert: Alert): Boolean {
        val attempts = retryDelaysMillis.size + 1
        for (attempt in 1..attempts) {
            val problem = runCatching { post(webhook, alert) }.rethrowCancellation().getOrElse { it.message ?: it::class.simpleName }
            if (problem == null) return true

            val wait = retryDelaysMillis.getOrNull(attempt - 1)
            if (wait == null) {
                staticLog(KLogger.Level.ERROR, TAG) { "$name: '${alert.subject}' failed after $attempts attempt(s), giving up: $problem" }
            } else {
                staticLog(KLogger.Level.WARN, TAG) { "$name: '${alert.subject}' failed (attempt $attempt of $attempts), next try in ${wait / 1000} s: $problem" }
                delay(wait)
            }
        }
        return false
    }

    /** One attempt. Returns what went wrong, null for a 2xx answer. */
    private suspend fun post(webhook: WebhookConfig, alert: Alert): String? {
        val values = mapOf("subject" to alert.subject, "body" to alert.body, "status" to alert.status, "monitor" to alert.monitor)
        val body = renderTemplate(webhook.body, values, escapeJson = webhook.isJson)
        val status = withTimeoutOrNull(timeoutMillis) {
            httpClient.post(webhook.url) {
                webhook.headers
                    .filterKeys { it.equals(HttpHeaders.ContentType, ignoreCase = true).not() }
                    .forEach { (name, value) -> header(name, value) }
                setBody(TextContent(body, ContentType.parse(webhook.contentType)))
            }.status
        } ?: return "no answer within ${timeoutMillis / 1000} s"
        return if (status.isSuccess()) null else "HTTP ${status.value}"
    }
}
