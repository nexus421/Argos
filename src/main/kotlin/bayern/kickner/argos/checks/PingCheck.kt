package bayern.kickner.argos.checks

import bayern.kickner.argos.config.PingCheck
import java.util.concurrent.TimeUnit

/** Extra time the ping process gets beyond `-W` before it is killed (covers process start and name resolution). */
private const val PING_GRACE_MS = 1000L

/** iputils ping as Debian installs it (package `iputils-ping`). Needs no root, only `CAP_NET_RAW` on some systems. */
const val PING_BINARY = "/usr/bin/ping"

private val rttPattern = Regex("""time[=<]([0-9]+(?:\.[0-9]+)?) ?ms""")

/** iputils prefixes errors with its own argv[0], e.g. `ping: ` or `/usr/bin/ping: `. */
private val toolPrefixPattern = Regex("""^\S*ping: """)

/**
 * Runs `ping -c 1 -W <timeout> -n -- <host>`. UP or DOWN comes from the exit code (0 reply, 1 no reply, 2 error),
 * the round trip from the `time=` field. A process that outlives the timeout is killed.
 */
suspend fun executePingCheck(check: PingCheck, timeoutSeconds: Long, binary: String = PING_BINARY): CheckResult {
    val timeoutMillis = timeoutSeconds.secondsToMillis()
    val startNanos = System.nanoTime()
    val timedOut = "Ping to ${check.host} timed out after $timeoutSeconds s"
    val outcome = blockingWithTimeout(timeoutMillis + 2 * PING_GRACE_MS) {
        runCatching { runPingProcess(binary, check.host, timeoutSeconds, timeoutMillis + PING_GRACE_MS) }
    } ?: return CheckResult(false, elapsedMillisSince(startNanos), timedOut)

    return outcome.fold(
        onSuccess = { (exitCode, output) ->
            if (exitCode == null) CheckResult(false, elapsedMillisSince(startNanos), timedOut)
            else parsePingOutput(exitCode, output, timeoutSeconds, elapsedMillisSince(startNanos))
        },
        onFailure = { CheckResult(false, elapsedMillisSince(startNanos), "Could not run $binary: ${it.message}") }
    )
}

/**
 * @return exit code and combined output, or a null exit code when the process had to be killed.
 */
private fun runPingProcess(binary: String, host: String, timeoutSeconds: Long, killAfterMillis: Long): Pair<Int?, String> {
    val process = ProcessBuilder(binary, "-c", "1", "-W", timeoutSeconds.toString(), "-n", "--", host)
        .redirectErrorStream(true)
        .apply { environment()["LC_ALL"] = "C" }
        .start()

    val finished = process.waitFor(killAfterMillis, TimeUnit.MILLISECONDS)
    if (finished.not()) {
        process.destroyForcibly()
        process.waitFor(PING_GRACE_MS, TimeUnit.MILLISECONDS)
        return null to ""
    }
    // `-c 1` output is a few hundred bytes, far below the pipe buffer, so reading after exit cannot block
    val output = process.inputStream.use { it.readAllBytes() }.decodeToString()
    return process.exitValue() to output
}

/**
 * Maps iputils exit code and output to a [CheckResult].
 *
 * @param fallbackMillis Duration to report when the output carries no `time=` field.
 */
fun parsePingOutput(exitCode: Int, output: String, timeoutSeconds: Long, fallbackMillis: Double): CheckResult {
    val rtt = rttPattern.find(output)?.groupValues?.get(1)?.toDoubleOrNull()
    return when (exitCode) {
        0 -> CheckResult(true, rtt ?: fallbackMillis, null)
        1 -> {
            val icmpError = output.lineSequence().firstOrNull { it.startsWith("From ") }?.trim()
            CheckResult(false, fallbackMillis, icmpError ?: "No ICMP reply within $timeoutSeconds s")
        }
        else -> {
            val detail = output.lineSequence().map { it.trim() }.lastOrNull { it.isNotEmpty() } ?: "exit code $exitCode"
            CheckResult(false, fallbackMillis, detail.replace(toolPrefixPattern, ""))
        }
    }
}
