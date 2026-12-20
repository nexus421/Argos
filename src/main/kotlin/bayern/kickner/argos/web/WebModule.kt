package bayern.kickner.argos.web

import bayern.kickner.argos.config.AppConfig
import bayern.kickner.argos.state.StateStore
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.http.content.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

/** Nothing but the page's own styles and the favicon, no script at all. */
private const val CONTENT_SECURITY_POLICY = "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; base-uri 'none'; form-action 'none'"

/** All routes: the status page on `/`, `/healthz` and the favicon. Everything is public and read-only. */
fun Application.argos(config: AppConfig, store: StateStore, health: Health) {
    intercept(ApplicationCallPipeline.Plugins) {
        call.response.header("X-Content-Type-Options", "nosniff")
        call.response.header("Content-Security-Policy", CONTENT_SECURITY_POLICY)
    }
    routing {
        get("/") { call.respondStatusPage(config, store) }
        get("/healthz") {
            val problems = health.problems()
            if (problems.isEmpty()) call.respondText("ok")
            else call.respondText(problems.joinToString("\n"), status = HttpStatusCode.ServiceUnavailable)
        }
        staticResources("/static", "static")
    }
}
