package bayern.kickner.argos.web

import bayern.kickner.argos.OFFLINE_THRESHOLD
import bayern.kickner.argos.notify.Notifier
import bayern.kickner.argos.state.StateStore
import java.time.Duration
import java.time.Instant

/** Answers for `/healthz` whether Argos can do its own job. DOWN monitors are no problem of Argos. */
class Health(private val store: StateStore, private val notifier: Notifier) {

    /** What is wrong, empty when Argos is healthy. Public, so without details. */
    fun problems(now: Instant = Instant.now()): List<String> {
        val savedAt = store.savedAt
        val stale = savedAt == null || Duration.between(savedAt, now) >= OFFLINE_THRESHOLD
        return listOfNotNull(
            "the state cannot be saved".takeIf { stale },
            "the last alert could not be delivered to every webhook".takeIf { notifier.isFailing }
        )
    }
}
