package bayern.kickner.argos

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CoroutinesTest : FunSpec({

    test("repeatEvery runs the block immediately and keeps going after it throws") {
        val scope = CoroutineScope(SupervisorJob())
        val calls = AtomicInteger()

        scope.repeatEvery(20.milliseconds, "test loop") {
            if (calls.incrementAndGet() == 1) throw IllegalStateException("first run fails")
        }

        eventually(2.seconds) { calls.get() shouldBeGreaterThanOrEqual 3 }
        scope.cancel()
    }

    test("a CancellationException from inside the block does not end the loop") {
        val scope = CoroutineScope(SupervisorJob())
        val calls = AtomicInteger()

        scope.repeatEvery(20.milliseconds, "test loop") {
            calls.incrementAndGet()
            runCatching { throw CancellationException("connection closed") }.rethrowCancellation().getOrThrow()
        }

        eventually(2.seconds) { calls.get() shouldBeGreaterThanOrEqual 3 }
        scope.cancel()
    }

    test("repeatEvery stops when its scope is cancelled") {
        val scope = CoroutineScope(SupervisorJob())
        val calls = AtomicInteger()
        scope.repeatEvery(20.milliseconds, "test loop") { calls.incrementAndGet() }
        eventually(2.seconds) { calls.get() shouldBeGreaterThanOrEqual 2 }

        scope.cancel()
        val afterCancel = calls.get()
        delay(200)

        calls.get() shouldBe afterCancel
    }
})
