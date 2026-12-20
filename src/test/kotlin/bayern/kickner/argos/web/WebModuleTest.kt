package bayern.kickner.argos.web

import bayern.kickner.argos.checks.CheckResult
import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.WebhookConfig
import bayern.kickner.argos.notify.Alert
import bayern.kickner.argos.notify.Notifier
import bayern.kickner.argos.state.StateStore
import bayern.kickner.argos.testConfig
import bayern.kickner.argos.testMonitor
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.testing.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import java.nio.file.Files
import java.time.Duration
import java.time.Instant

private class Harness(val config: AppConfig) {
    val store = StateStore.open(Files.createTempDirectory("argos-web").toString())
    val scope = CoroutineScope(SupervisorJob())
    val notifier = Notifier(config.webhooks, HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), scope, emptyList())
    val health = Health(store, notifier)

    fun web(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        application { argos(config, store, health) }
        block()
    }
}

class WebModuleTest : FunSpec({

    test("the status page shows public monitors with state, uptime and latency") {
        val harness = Harness(testConfig(listOf(testMonitor("Web"), testMonitor("Database"), testMonitor("Router", public = false))))
        val at = Instant.now()
        harness.store.record("Web", CheckResult(true, 0.036, null), at, 1)
        harness.store.record("Database", CheckResult(true, 20.0, null), at, 1)
        harness.store.record("Database", CheckResult(false, 5000.0, "db.internal:5432 refused"), at, 1)
        harness.store.record("Router", CheckResult(false, 1.0, null), at, 1)

        harness.web {
            val response = client.get("/")
            val html = response.bodyAsText()
            html shouldContain "Test status"
            html shouldContain "1 of 2 services down"
            html shouldContain "100 % up in 30 days, 0.04 ms, checked "
            html shouldContain "50.00 % up in 30 days, 5000 ms, checked "
            Regex("class=\"history\"").findAll(html).count() shouldBe 2
            html shouldContain "1 of 2 checks ok, 50.00 % up, avg 20 ms"
            html shouldContain "url(#iris-red)"
            // Neither hidden monitors nor error texts, the page is public
            html shouldNotContain "Router"
            html shouldNotContain "db.internal"
            html shouldNotContain "<script"
            response.headers["Content-Security-Policy"]!! shouldContain "default-src 'none'"
            response.headers["X-Content-Type-Options"] shouldBe "nosniff"
        }
    }

    test("the summary only claims that all is well once everything was checked") {
        val harness = Harness(testConfig(listOf(testMonitor("A"), testMonitor("B"))))
        harness.store.record("A", CheckResult(true, 1.0, null), Instant.now(), 1)
        harness.web { client.get("/").bodyAsText() shouldContain "Waiting for the first checks" }
        harness.store.record("B", CheckResult(true, 1.0, null), Instant.now(), 1)
        harness.web { client.get("/").bodyAsText() shouldContain "All services are up" }
    }

    test("names are escaped") {
        Harness(testConfig(listOf(testMonitor("<script>alert(1)</script>")))).web {
            client.get("/").bodyAsText() shouldContain "&lt;script&gt;"
        }
    }

    test("healthz is ok after a save, also while a monitor is DOWN") {
        val harness = Harness(testConfig(listOf(testMonitor("Web"))))
        harness.store.record("Web", CheckResult(false, 1.0, null), Instant.now(), 1)
        harness.store.save()
        harness.web {
            client.get("/healthz").status shouldBe HttpStatusCode.OK
            client.get("/healthz").bodyAsText() shouldBe "ok"
        }
    }

    test("healthz fails when nothing was saved for two minutes") {
        val harness = Harness(testConfig(listOf(testMonitor("Web"))))
        harness.store.save(Instant.now().minus(Duration.ofMinutes(2)))
        harness.web { client.get("/healthz").status shouldBe HttpStatusCode.ServiceUnavailable }
    }

    test("healthz fails after an alert got lost, without naming the webhook") {
        val harness = Harness(testConfig(listOf(testMonitor("Web")), listOf(WebhookConfig("http://knot.internal/hook"))))
        harness.store.save()
        harness.notifier.send(Alert("DOWN", "Web", "s", "b"))
        harness.scope.coroutineContext.job.children.toList().joinAll()

        harness.web {
            val response = client.get("/healthz")
            response.status shouldBe HttpStatusCode.ServiceUnavailable
            response.bodyAsText() shouldContain "could not be delivered"
            response.bodyAsText() shouldNotContain "knot.internal"
        }
    }

    test("the favicon is served, removed pages are gone") {
        Harness(testConfig(listOf(testMonitor("Web")))).web {
            client.get("/static/favicon.svg").status shouldBe HttpStatusCode.OK
            listOf("/setup", "/setup/validate", "/status/public").forEach { client.get(it).status shouldBe HttpStatusCode.NotFound }
        }
    }
})
