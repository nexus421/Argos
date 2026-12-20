package bayern.kickner.argos.notify

import bayern.kickner.argos.config.WebhookConfig
import bayern.kickner.klogger.KLogger
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.http.*
import kotlinx.coroutines.*
import java.util.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val alert = Alert("DOWN", "Web \"1\"", "Web is DOWN", "Reason: x\nSecond line")

/** Records every request; [answer] decides per host and attempt (1-based). */
private class Endpoint(private val answer: suspend (host: String, attempt: Int) -> HttpStatusCode) {
    val requests: MutableList<HttpRequestData> = Collections.synchronizedList(mutableListOf())
    val client = HttpClient(MockEngine { request ->
        requests += request
        respond("", answer(request.url.host, requests.count { it.url.host == request.url.host }))
    })
    val scope = CoroutineScope(SupervisorJob())

    fun notifier(
        vararg webhooks: WebhookConfig,
        retries: List<Duration> = List(3) { 1.milliseconds },
        timeout: Duration = 5.seconds
    ) =
        Notifier(webhooks.toList(), client, scope, retries, timeout)

    suspend fun await() = scope.coroutineContext.job.children.toList().joinAll()
}

class NotifierTest : FunSpec({

    test("without a template KNot's format is sent as JSON with the configured headers") {
        val endpoint = Endpoint { _, _ -> HttpStatusCode.OK }
        endpoint.notifier(WebhookConfig("http://knot/hook", mapOf("X-API-Key" to "key"))).send(alert)
        endpoint.await()

        val request = endpoint.requests.single()
        request.method shouldBe HttpMethod.Post
        request.headers["X-API-Key"] shouldBe "key"
        request.body.contentType.toString() shouldBe "application/json"
        request.body.toByteArray().decodeToString() shouldBe """{"subject": "Web is DOWN", "body": "Reason: x\nSecond line"}"""
    }

    test("a template with its own content type is sent unescaped") {
        val endpoint = Endpoint { _, _ -> HttpStatusCode.OK }
        endpoint.notifier(WebhookConfig("http://ntfy/t", mapOf("content-type" to "text/plain"), "{{status}} {{monitor}}")).send(alert)
        endpoint.await()

        endpoint.requests.single().body.contentType.toString() shouldBe "text/plain"
        endpoint.requests.single().body.toByteArray().decodeToString() shouldBe "DOWN Web \"1\""
    }

    test("a delivery is repeated until it succeeds") {
        val endpoint = Endpoint { _, attempt -> if (attempt < 3) HttpStatusCode.BadGateway else HttpStatusCode.NoContent }
        val notifier = endpoint.notifier(WebhookConfig("http://knot/hook"))
        notifier.send(alert)
        endpoint.await()

        endpoint.requests.size shouldBe 3
        notifier.isFailing shouldBe false
    }

    test("a dead webhook is given up after four attempts, logged without its URL, and does not stop the other one") {
        val logged = Collections.synchronizedList(mutableListOf<String>())
        KLogger.configure { logToCustom { _, _, message -> logged += message } }
        val endpoint = Endpoint { host, _ -> if (host == "dead") HttpStatusCode.NotFound else HttpStatusCode.OK }
        val notifier = endpoint.notifier(WebhookConfig("http://dead/secret-token"), WebhookConfig("http://alive/hook"))
        notifier.send(alert)
        endpoint.await()

        endpoint.requests.map { it.url.host } shouldContainExactlyInAnyOrder listOf("dead", "dead", "dead", "dead", "alive")
        notifier.isFailing shouldBe true
        logged.last() shouldContain "Webhook 1 (dead): 'Web is DOWN' failed after 4 attempt(s), giving up: HTTP 404"
        logged.joinToString() shouldNotContain "secret-token"
    }

    test("an UP never overtakes the DOWN that is still being retried") {
        val endpoint = Endpoint { _, attempt -> if (attempt < 3) HttpStatusCode.BadGateway else HttpStatusCode.OK }
        val notifier = endpoint.notifier(
            WebhookConfig("http://knot/hook", body = """{"s": "{{status}}"}"""),
            retries = List(3) { 50.milliseconds })
        notifier.send(alert)
        notifier.send(alert.copy(status = "UP"))
        endpoint.await()

        endpoint.requests.map { it.body.toByteArray().decodeToString() } shouldBe listOf("DOWN", "DOWN", "DOWN", "UP").map { """{"s": "$it"}""" }
    }

    test("the next successful delivery clears the failure") {
        val endpoint = Endpoint { _, attempt -> if (attempt == 1) HttpStatusCode.NotFound else HttpStatusCode.OK }
        val notifier = endpoint.notifier(WebhookConfig("http://knot/hook"), retries = emptyList())
        notifier.send(alert)
        endpoint.await()
        notifier.isFailing shouldBe true

        notifier.send(alert)
        endpoint.await()
        notifier.isFailing shouldBe false
    }

    test("an endpoint that never answers counts as failed, the log names the limits in seconds") {
        val logged = Collections.synchronizedList(mutableListOf<String>())
        KLogger.configure { logToCustom { _, _, message -> logged += message } }
        val endpoint = Endpoint { _, _ -> delay(60_000); HttpStatusCode.OK }
        val notifier =
            endpoint.notifier(WebhookConfig("http://knot/hook"), retries = listOf(1.seconds), timeout = 1.seconds)
        notifier.send(alert)
        endpoint.await()

        notifier.isFailing shouldBe true
        logged.joinToString() shouldContain "next try in 1 s: no answer within 1 s"
    }
})
