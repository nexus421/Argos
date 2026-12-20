package bayern.kickner.argos

import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.config.Check
import bayern.kickner.argos.config.Monitor
import bayern.kickner.argos.config.TcpCheck
import bayern.kickner.argos.config.WebhookConfig

fun testConfig(monitors: List<Monitor>, webhooks: List<WebhookConfig> = emptyList(), failuresBeforeAlert: Int = 1) =
    AppConfig("Test status", "127.0.0.1", 0, "unused", failuresBeforeAlert, monitors, webhooks)

fun testMonitor(name: String, check: Check = TcpCheck("127.0.0.1", 1), public: Boolean = true) =
    Monitor(name, check, intervalSeconds = 1, timeoutSeconds = 1, public = public)
