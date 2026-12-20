package bayern.kickner.argos.state

import bayern.kickner.argos.checks.CheckResult
import bayern.kickner.klogger.KLogger
import bayern.kickner.klogger.staticLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.time.Instant

private const val TAG = "StateStore"

// Unknown fields are fine here: an older Argos can read the file of a newer one
private val json = Json { ignoreUnknownKeys = true }

/**
 * Holds the [State] in memory and writes it to `state.json`.
 *
 * Checks only change the memory, [save] writes the file. It is replaced atomically, so a crash or power cut leaves
 * either the old or the new version, never half a file.
 */
class StateStore private constructor(private val file: Path, initial: State) {
    private val lock = Any()
    private val writer = Dispatchers.IO.limitedParallelism(1)

    @Volatile
    private var state: State = initial

    /** Time of the last successful save, null if there is none yet, also not from an earlier run. */
    val savedAt: Instant? get() = state.savedAt.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it) }

    /** Current state of the monitor [name], empty if it was never checked. */
    fun monitor(name: String): MonitorState = state.monitors[name] ?: MonitorState()

    /** Adds a check result, see [MonitorState.record]. Returns the state before and the change to report, if any. */
    fun record(name: String, result: CheckResult, now: Instant, failuresBeforeAlert: Int): Pair<MonitorState, StateChange?> =
        synchronized(lock) {
            val before = monitor(name)
            val (next, change) = before.record(result, now, failuresBeforeAlert)
            state = state.copy(monitors = state.monitors + (name to next))
            before to change
        }

    /** Writes the state with [now] as time of the save. Throws when the file cannot be written. */
    suspend fun save(now: Instant = Instant.now()) = withContext(writer) {
        val text = json.encodeToString(state.copy(savedAt = now.toEpochMilli()))
        replaceFile(text)
        synchronized(lock) { state = state.copy(savedAt = now.toEpochMilli()) }
    }

    private fun replaceFile(text: String) {
        val temporary = file.resolveSibling("${file.fileName}.tmp")
        FileChannel.open(temporary, CREATE, WRITE, TRUNCATE_EXISTING).use { channel ->
            val buffer = Charsets.UTF_8.encode(text)
            while (buffer.hasRemaining()) channel.write(buffer)
            channel.force(true)
        }
        Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
        // The rename itself is only safe from a power cut once the directory is on disk
        FileChannel.open(file.parent, READ).use { it.force(true) }
    }

    companion object {
        /**
         * Reads `state.json` in [dataDir], which is created if missing. A damaged file is kept as `state.json.broken` and
         * Argos starts without history: monitoring matters more than old numbers. Throws when the directory or the file
         * cannot be accessed.
         */
        fun open(dataDir: String, now: Instant = Instant.now()): StateStore {
            val directory = File(dataDir).absoluteFile.toPath()
            Files.createDirectories(directory)
            val file = directory.resolve("state.json")
            if (Files.exists(file).not()) return StateStore(file, State())

            // Not readString: it throws on invalid bytes, which are just another kind of damage
            val text = Files.readAllBytes(file).decodeToString()
            val stored = runCatching { json.decodeFromString<State>(text) }.getOrElse {
                if (it !is SerializationException) throw it
                val broken = directory.resolve("state.json.broken")
                Files.move(file, broken, REPLACE_EXISTING)
                staticLog(KLogger.Level.ERROR, TAG) { "state.json is damaged and was moved to $broken, starting without history" }
                State()
            }
            // Forgets monitors that were removed from the config once their last day is out of the history
            val kept = stored.monitors.filterValues { it.days.within(now.utcDay()).isNotEmpty() }
            return StateStore(file, stored.copy(monitors = kept))
        }
    }
}
