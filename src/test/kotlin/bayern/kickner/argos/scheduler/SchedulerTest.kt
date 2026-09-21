package bayern.kickner.argos.scheduler

import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.MonitorConfig
import bayern.kickner.argos.config.TcpCheckConfig
import bayern.kickner.argos.config.WebhookConfig
import bayern.kickner.argos.db.*
import bayern.kickner.argos.notify.NotificationDispatcher
import bayern.kickner.argos.selfmonitor.readLastHeartbeat
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.*
import java.net.ServerSocket
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds

/** A closed port every TCP check fails on quickly; the socket can be re-opened to simulate a recovery. */
private fun freePort(): Int = ServerSocket(0).use { it.localPort }

private fun config(port: Int) = AppConfig(
    monitors = listOf(MonitorConfig("m1", "M", intervalSeconds = 1, timeoutSeconds = 1, check = TcpCheckConfig("127.0.0.1", port))),
    webhookChannels = listOf(WebhookConfig("hook", "https://hooks.example/x", bodyTemplate = "{{status}}|{{body}}")),
    flappingThreshold = 1
)

private class Harness(port: Int = freePort()) {
    val config = config(port)
    val deliveries: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val endpointDown = AtomicBoolean(false)
    val client = HttpClient(MockEngine { request ->
        if (endpointDown.get()) respond("", HttpStatusCode.ServiceUnavailable)
        else {
            deliveries += String(request.body.toByteArray())
            respond("", HttpStatusCode.OK)
        }
    })
    val db: AppDatabase = connectDatabase(Files.createTempDirectory("argos-scheduler").toFile().absolutePath)
    val scope = CoroutineScope(SupervisorJob())
    val notificationScope = CoroutineScope(SupervisorJob())
    val scheduler = Scheduler(config, db.database, scope, notificationScope, NotificationDispatcher(config, client, retryDelaysMillis = emptyList()))

    suspend fun start() {
        scheduler.restoreState()
        scheduler.start()
    }

    fun close() {
        scope.cancel()
        notificationScope.cancel()
        db.close()
    }
}

class SchedulerTest : FunSpec({

    test("a DOWN alert is queued with the result, delivered once, then removed; the monitor is released for the next tick") {
        val harness = Harness()
        harness.start()

        eventually(6.seconds) {
            harness.deliveries.map { it.substringBefore('|') } shouldBe listOf("DOWN") // exactly one although the monitor stays DOWN
            pendingAlerts(harness.db.database).shouldBeEmpty()                        // confirmed -> row removed
            latestResults(
                harness.db.database,
                "m1",
                10
            ).size shouldBeGreaterThan 1   // the monitor loop went on after the alert
        }
        // A redelivered DOWN would otherwise look like a fresh one; webhooks carry no timestamp of their own
        harness.deliveries.single().substringAfter('|') shouldMatch Regex("Detected at \\d{2}\\.\\d{2}\\.\\d{4} \\d{2}:\\d{2}:\\d{2} UTC\\. .*")
        harness.close()
    }

    test("an alert whose delivery failed stays queued and is delivered by the next redelivery pass") {
        val harness = Harness()
        harness.endpointDown.set(true)
        harness.start()

        eventually(6.seconds) {
            pendingAlerts(harness.db.database).single().channelIds shouldBe listOf("hook")
        }
        harness.deliveries.shouldBeEmpty()

        harness.endpointDown.set(false)
        // The failed delivery releases its claim on the alert only after narrowing the row, and a pass that arrives
        // in that window skips the alert by design — so keep triggering passes, as the periodic retry does.
        eventually(6.seconds) {
            harness.scheduler.redeliverPendingAlerts()
            harness.deliveries.map { it.substringBefore('|') } shouldBe listOf("DOWN")
            pendingAlerts(harness.db.database).shouldBeEmpty()
        }
        harness.close()
    }

    test("concurrent redelivery passes over the same queued alert deliver it exactly once") {
        val harness = Harness()
        harness.endpointDown.set(true)
        harness.start()
        eventually(6.seconds) { pendingAlerts(harness.db.database).single() }
        harness.scope.cancel() // stop the loops so only the explicit passes below touch the queue

        harness.endpointDown.set(false)
        // Same window as above: the first delivery may still hold its claim, so fire the five concurrent passes
        // until one round gets through — the "exactly one DOWN" assertion is what proves the claim logic.
        eventually(6.seconds) {
            coroutineScope { repeat(5) { launch { harness.scheduler.redeliverPendingAlerts() } } }
            pendingAlerts(harness.db.database).shouldBeEmpty()
            harness.deliveries.map { it.substringBefore('|') } shouldBe listOf("DOWN")
        }
        harness.close()
    }

    test("start() runs the heartbeat loop") {
        val harness = Harness()
        readLastHeartbeat(harness.db.database).shouldBeNull()

        harness.start()

        eventually(3.seconds) { readLastHeartbeat(harness.db.database).shouldNotBeNull() }
        harness.close()
    }

    test("start() runs the retention cleanup: history older than retentionDays is purged") {
        val harness = Harness()
        // A monitor that is no longer configured: nothing writes new rows for it, so only the cleanup can empty it
        val stale = Instant.now().minus(Duration.ofDays(harness.config.retentionDays + 1L))
        recordCheck(harness.db.database, CheckHistoryEntry("retired", stale, true, 1.0, null), null)
        latestResults(harness.db.database, "retired", 10).size shouldBe 1

        harness.start()

        eventually(3.seconds) { latestResults(harness.db.database, "retired", 10).shouldBeEmpty() }
        harness.close()
    }

    test("a heartbeat that arrives late by the gap threshold reports a scheduler pause, a punctual one does not") {
        val harness = Harness()
        val start = Instant.now()
        val threshold = harness.config.heartbeatGapMinutesThreshold * 60L

        harness.scheduler.heartbeat(now = start.plusSeconds(HEARTBEAT_INTERVAL.inWholeSeconds + threshold - 1))
        delay(300)
        harness.deliveries.shouldBeEmpty()

        harness.scheduler.heartbeat(now = start.plusSeconds(2 * HEARTBEAT_INTERVAL.inWholeSeconds + 2 * threshold))
        eventually(3.seconds) {
            harness.deliveries.single() shouldMatch Regex("SYSTEM\\|No checks ran between .* and .* \\((\\d+) s\\).*")
        }
        harness.close()
    }

    test("the recovery alert names the start and length of the outage") {
        val port = freePort()
        val harness = Harness(port)
        harness.start()
        eventually(6.seconds) { harness.deliveries.map { it.substringBefore('|') } shouldBe listOf("DOWN") }

        ServerSocket(port).use {
            eventually(6.seconds) {
                harness.deliveries.map { it.substringBefore('|') } shouldBe listOf("DOWN", "UP")
            }
        }

        val recovery = harness.deliveries.last().substringAfter('|')
        recovery shouldMatch Regex("Recovered\\. Down since \\d{2}\\.\\d{2}\\.\\d{4} \\d{2}:\\d{2}:\\d{2} UTC \\(\\d+ s\\)\\.")
        recovery shouldContain " s)"
        harness.close()
    }
})
