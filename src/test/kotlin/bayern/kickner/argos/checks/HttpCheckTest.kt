package bayern.kickner.argos.checks

import bayern.kickner.argos.config.HttpCheck
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.client.*
import io.ktor.client.engine.cio.*
import io.ktor.client.engine.mock.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.http.*
import io.ktor.server.engine.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import io.ktor.server.cio.CIO as ServerCIO

private fun client(status: HttpStatusCode = HttpStatusCode.OK, body: String = "ok", delayMs: Long = 0, seen: MutableList<HttpRequestData> = mutableListOf()) =
    HttpClient(MockEngine { request ->
        seen += request
        if (delayMs > 0) delay(delayMs)
        respond(body, status, headersOf("Content-Type", "text/plain; charset=utf-8"))
    })

class HttpCheckTest : FunSpec({

    val base = HttpCheck(url = "https://svc.example/health")

    test("succeeds when the status code is expected") {
        executeHttpCheck(base, 2, client()).success shouldBe true
        executeHttpCheck(base.copy(status = listOf(200, 204)), 2, client(HttpStatusCode.NoContent)).success shouldBe true
    }

    test("fails with the actual and the expected status code") {
        val result = executeHttpCheck(base, 2, client(HttpStatusCode.ServiceUnavailable))

        result.success shouldBe false
        result.message shouldBe "HTTP 503, expected 200"
    }

    test("contains ignores case and finds text inside HTML") {
        val check = base.copy(contains = "welcome back")

        executeHttpCheck(check, 2, client(body = "<html><h1>Welcome Back!</h1></html>")).success shouldBe true
        executeHttpCheck(check, 2, client(body = "<html>Error</html>")).message shouldBe "HTTP 200, but the body does not contain 'welcome back'"
    }

    test("only the first HTTP_BODY_LIMIT_BYTES of the body are searched") {
        val filler = "x".repeat(HTTP_BODY_LIMIT_BYTES)
        val check = base.copy(contains = "MARKER")

        executeHttpCheck(check, 2, client(body = "MARKER$filler")).success shouldBe true
        executeHttpCheck(check, 2, client(body = "${filler}MARKER")).success shouldBe false
    }

    test("sends a GET with the configured headers") {
        val seen = mutableListOf<HttpRequestData>()

        executeHttpCheck(base.copy(headers = mapOf("X-Token" to "abc")), 2, client(seen = seen))

        seen.single().method shouldBe HttpMethod.Get
        seen.single().headers["X-Token"] shouldBe "abc"
    }

    test("the real client does not follow redirects and names the target without its query") {
        val server = embeddedServer(ServerCIO, port = 0, host = "127.0.0.1") {
            routing { get("/") { call.respondRedirect("https://login.example/authorize?state=secret") } }
        }.start()
        val url = "http://127.0.0.1:${server.engine.resolvedConnectors().single().port}/"

        val result = executeHttpCheck(HttpCheck(url), 5)
        result.message shouldBe "HTTP 302, expected 200, redirects to https://login.example/authorize"
        executeHttpCheck(HttpCheck(url, status = listOf(302)), 5).success shouldBe true
        server.stop(0, 0)
    }

    test("the shared client leaves request and connect timeouts to the caller") {
        // CIO defaults to 15 s per request and 5 s per connect, either would cut off a monitor with a larger timeout
        val engineConfig = sharedHttpClient.engine.config as CIOEngineConfig
        engineConfig.requestTimeout shouldBe 0L
        engineConfig.endpoint.connectTimeout shouldBe HttpTimeoutConfig.INFINITE_TIMEOUT_MS
    }

    test("fails with a timeout message when the request takes too long") {
        val result = executeHttpCheck(base, 1, client(delayMs = 5000))

        result.success shouldBe false
        result.message shouldContain "timed out after 1 s"
    }

    test("cancellation of the caller is not reported as a failed check") {
        var result: CheckResult? = null
        coroutineScope {
            val job = launch { result = executeHttpCheck(base, 10, client(delayMs = 5000)) }
            delay(200)
            job.cancelAndJoin()
        }
        result.shouldBeNull()
    }
})
