package bayern.kickner.argos

import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import kotlinx.coroutines.*
import kotlin.time.Duration

private const val TAG = "Loop"

/**
 * `runCatching` also catches coroutine cancellation, which must propagate so a shutdown does not get
 * reported as a failed check or a failed delivery. Timeouts stay regular failures.
 */
fun <T> Result<T>.rethrowCancellation(): Result<T> = onFailure {
    val isCancellation = it is CancellationException && it !is TimeoutCancellationException
    if (isCancellation) throw it
}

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
