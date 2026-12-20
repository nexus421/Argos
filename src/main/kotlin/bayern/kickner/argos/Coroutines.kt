package bayern.kickner.argos

import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import kotlinx.coroutines.*
import kotlin.time.Duration

private const val TAG = "Loop"

/**
 * `runCatching` also catches the cancellation of the own coroutine, which must propagate: a shutdown is no failed check
 * or delivery. Only a coroutine that is really cancelled counts. Libraries also throw `CancellationException`, for
 * example for a broken connection, that stays a failure and must not end the loop of a monitor.
 */
suspend fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure { currentCoroutineContext().ensureActive() }

/**
 * Runs [block] now and then again after every pause of [interval]; the block's own duration adds to the period.
 * A failing run is logged under [name] and the loop carries on; only cancellation of the scope ends it.
 */
fun CoroutineScope.repeatEvery(interval: Duration, name: String, block: suspend () -> Unit): Job = launch {
    while (isActive) {
        runCatching { block() }
            .rethrowCancellation()
            .onFailure {
                staticLog(
                    KLogger.Level.ERROR,
                    TAG
                ) { "$name failed, continuing: ${it::class.simpleName}: ${it.message}" }
            }
        delay(interval)
    }
}
