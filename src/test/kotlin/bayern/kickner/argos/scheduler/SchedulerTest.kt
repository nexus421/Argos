package bayern.kickner.argos.scheduler

import bayern.kickner.argos.config.TcpCheck
import bayern.kickner.argos.config.WebhookConfig
import bayern.kickner.argos.notify.Notifier
import bayern.kickner.argos.state.StateStore
import bayern.kickner.argos.testConfig
import bayern.kickner.argos.testMonitor
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldMatch
import io.ktor.client.*
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.*
import kotlin.time.Duration.Companion.seconds

private const val TIME = """\d{2}\.\d{2}\.\d{4} \d{2}:\d{2}:\d{2} UTC"""

/** A closed port every TCP check fails on quickly, it can be opened to simulate a recovery. */
private fun freePort(): Int = ServerSocket(0).use { it.localPort }

private class Harness(port: Int, val dir: File = Files.createTempDirectory("argos-scheduler").toFile()) {
    val deliveries: MutableList<String> = Collections.synchronizedList(mutableListOf())
    val store = StateStore.open(dir.path)
    val scope = CoroutineScope(SupervisorJob())
    private val client = HttpClient(MockEngine { request ->
        deliveries += request.body.toByteArray().decodeToString()
        respond("", HttpStatusCode.OK)
    })
    private val webhook = WebhookConfig("http://h", mapOf("Content-Type" to "text/plain"), "{{status}}|{{subject}}|{{body}}")
    private val config = testConfig(listOf(testMonitor("Web", TcpCheck("127.0.0.1", port))), listOf(webhook))

    fun start() = Scheduler(config, store, Notifier(config.webhooks, client, scope), scope).start()
    fun statuses() = deliveries.map { it.substringBefore('|') }
}

class SchedulerTest : FunSpec({

    test("a monitor that stays DOWN alerts once, also after a restart") {
        val port = freePort()
        val first = Harness(port)
        first.start()
        eventually(6.seconds) {
            first.statuses() shouldBe listOf("DOWN")
            first.store.monitor("Web").failures shouldBeGreaterThan 1
        }
        first.deliveries.single() shouldMatch Regex("DOWN\\|Web is DOWN\\|Since: $TIME\\nFailed checks in a row: 1\\nReason: .+")
        first.scope.cancel()

        // The DOWN was saved with the alert, not only by the next regular save
        val second = Harness(port, first.dir)
        second.store.monitor("Web").down shouldBe true
        second.start()
        eventually(6.seconds) { second.store.monitor("Web").failures shouldBeGreaterThan 2 }
        second.statuses() shouldBe emptyList()
        second.scope.cancel()
    }

    test("the recovery names start and length of the outage") {
        val port = freePort()
        val harness = Harness(port)
        harness.start()
        eventually(6.seconds) { harness.statuses() shouldBe listOf("DOWN") }

        ServerSocket(port).use { eventually(6.seconds) { harness.statuses() shouldBe listOf("DOWN", "UP") } }

        harness.deliveries.last() shouldMatch Regex("UP\\|Web is UP again\\|Down since: $TIME\\nUp since: $TIME\\nDuration: \\d+ s")
        harness.scope.cancel()
    }

    test("a full or vanished disk does not stop the alert") {
        val harness = Harness(freePort())
        harness.dir.deleteRecursively()
        harness.start()

        eventually(6.seconds) { harness.statuses() shouldBe listOf("DOWN") }
        harness.scope.cancel()
    }

    test("the state is saved right at the start") {
        val harness = Harness(freePort())
        harness.start()
        eventually(3.seconds) { harness.store.savedAt.shouldNotBeNull() }
        harness.scope.cancel()
    }
})
