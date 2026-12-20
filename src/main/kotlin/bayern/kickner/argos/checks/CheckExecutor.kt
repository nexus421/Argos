package bayern.kickner.argos.checks

import bayern.kickner.argos.config.Check
import bayern.kickner.argos.config.HttpCheck
import bayern.kickner.argos.config.PingCheck
import bayern.kickner.argos.config.TcpCheck

/** Runs [check] with a limit of [timeoutSeconds]. */
suspend fun executeCheck(check: Check, timeoutSeconds: Long): CheckResult = when (check) {
    is HttpCheck -> executeHttpCheck(check, timeoutSeconds)
    is TcpCheck -> executeTcpCheck(check, timeoutSeconds)
    is PingCheck -> executePingCheck(check, timeoutSeconds)
}
