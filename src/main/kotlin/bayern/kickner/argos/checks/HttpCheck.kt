package bayern.kickner.argos.checks

import bayern.kickner.argos.config.HttpCheck
import bayern.kickner.argos.rethrowCancellation
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.io.readByteArray
import kotlin.time.Duration.Companion.seconds

/** Bytes of a response searched for `contains`, protects the heap against huge responses. */
const val HTTP_BODY_LIMIT_BYTES = 1024 * 1024

/**
 * The one HTTP client, for checks and webhooks. It never follows redirects: an app that redirects to its login page
 * would otherwise be reported by the state of the identity provider. Ktor's own timeouts are off, only the caller's
 * `withTimeout` ends a request. Their messages would also carry the full URL, which may hold a token, into the log.
 */
val sharedHttpClient: HttpClient by lazy {
    HttpClient(CIO) {
        followRedirects = false
        engine {
            requestTimeout = 0
            endpoint { connectTimeout = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
        }
    }
}

/** Sends the GET of [check] and compares status and, if configured, body. */
suspend fun executeHttpCheck(check: HttpCheck, timeoutSeconds: Long, client: HttpClient = sharedHttpClient): CheckResult {
    val startNanos = System.nanoTime()
    return runCatching {
        withTimeout(timeoutSeconds.seconds) {
            client.prepareGet(check.url) {
                check.headers.forEach { (name, value) -> header(name, value) }
            }.execute { response -> problemOf(check, response) }
        }
    }.rethrowCancellation().fold(
        onSuccess = { problem -> CheckResult(problem == null, elapsedMillisSince(startNanos), problem) },
        onFailure = {
            val timedOut = it is TimeoutCancellationException
            val message = if (timedOut) "Request timed out after $timeoutSeconds s" else it.message ?: it::class.simpleName
            CheckResult(false, elapsedMillisSince(startNanos), message)
        }
    )
}

/** What is wrong with [response], null when it is as expected. */
private suspend fun problemOf(check: HttpCheck, response: HttpResponse): String? {
    val code = response.status.value
    if (code !in check.status) {
        // Without the query, a login redirect carries state and nonce there
        val redirect = response.headers[HttpHeaders.Location]?.let { ", redirects to ${it.substringBefore('?')}" }.orEmpty()
        return "HTTP $code, expected ${check.status.joinToString(" or ")}$redirect"
    }
    val text = check.contains ?: return null
    val found = readBodyPrefix(response).contains(text, ignoreCase = true)
    return if (found) null else "HTTP $code, but the body does not contain '$text'"
}

private suspend fun readBodyPrefix(response: HttpResponse): String {
    val bytes = response.bodyAsChannel().readBuffer(HTTP_BODY_LIMIT_BYTES.toLong()).readByteArray()
    return String(bytes, response.contentType()?.charset() ?: Charsets.UTF_8)
}
