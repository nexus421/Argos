package bayern.kickner.argos.state

import bayern.kickner.argos.checks.CheckResult
import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant

private val now = Instant.parse("2026-12-20T12:00:00Z")
private val bad = CheckResult(false, 5.0, "broken")

private fun directory(): File = Files.createTempDirectory("argos-state").toFile()

class StateStoreTest : FunSpec({

    test("what was saved is there after a restart, a DOWN monitor does not alert again") {
        val dir = File(directory(), "created/on/demand")
        val store = StateStore.open(dir.path)
        store.savedAt.shouldBeNull()
        store.record("Web", bad, now, failuresBeforeAlert = 1).second shouldBe StateChange.DOWN
        store.save(now)

        val reopened = StateStore.open(dir.path, now)
        reopened.savedAt shouldBe now
        reopened.monitor("Web") shouldBe store.monitor("Web")
        reopened.record("Web", bad, now, failuresBeforeAlert = 1).second.shouldBeNull()
        dir.list()!!.toList() shouldBe listOf("state.json")
    }

    test("a damaged file is kept aside and Argos starts without history") {
        val dir = directory()
        File(dir, "state.json").writeText("""{"savedAt": 1, "monit""")

        StateStore.open(dir.path).savedAt.shouldBeNull()
        File(dir, "state.json.broken").readText() shouldBe """{"savedAt": 1, "monit"""
    }

    test("a file of binary garbage counts as damaged too") {
        val dir = directory()
        File(dir, "state.json").writeBytes(byteArrayOf(-1, -2, 0, 65))

        StateStore.open(dir.path).savedAt.shouldBeNull()
        File(dir, "state.json.broken").exists() shouldBe true
    }

    test("fields of a newer version are ignored") {
        val dir = directory()
        File(dir, "state.json").writeText("""{"savedAt": 5, "monitors": {}, "future": true}""")
        StateStore.open(dir.path).savedAt shouldBe Instant.ofEpochMilli(5)
    }

    test("a monitor without checks for the whole history is forgotten") {
        val dir = directory()
        val store = StateStore.open(dir.path)
        store.record("Old", bad, now.minus(Duration.ofDays(30)), 3)
        store.record("Recent", bad, now.minus(Duration.ofDays(29)), 3)
        store.save(now)

        val reopened = StateStore.open(dir.path, now)
        reopened.monitor("Old") shouldBe MonitorState()
        reopened.monitor("Recent").failures shouldBe 1
    }

    test("a failed save throws and keeps the time of the last good one") {
        val dir = directory()
        val store = StateStore.open(dir.path)
        store.save(now)
        dir.deleteRecursively()

        shouldThrowAny { store.save(now.plusSeconds(30)) }
        store.savedAt shouldBe now
    }

    test("a file in place of the directory is an error") {
        val file = Files.createTempFile("argos-state", "").toFile()
        shouldThrowAny { StateStore.open(file.path) }
    }
})
