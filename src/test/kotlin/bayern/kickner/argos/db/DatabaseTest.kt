package bayern.kickner.argos.db

import io.kotest.assertions.throwables.shouldThrowAny
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.nio.file.Files
import java.time.Instant

private fun pragma(name: String): String =
    TransactionManager.current().exec("PRAGMA $name") { rs -> rs.next(); rs.getString(1) } ?: "null"

private fun freshDir() = Files.createTempDirectory("argos-schema").toFile().absolutePath

private val now: Instant = Instant.parse("2026-01-01T12:00:00Z")

private fun storedSchemaVersion(appDatabase: AppDatabase): Int =
    transaction(appDatabase.database) { SchemaVersionTable.selectAll().single()[SchemaVersionTable.version] }

private fun tableExists(appDatabase: AppDatabase, name: String): Boolean = transaction(appDatabase.database) {
    exec("SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '$name'") { rs -> rs.next(); rs.getInt(1) } == 1
}

class DatabaseTest : FunSpec({

    test("writes and reads a CheckHistory record using the serialized write dispatcher") {
        val tempDir = Files.createTempDirectory("argos-db-test").toFile()
        val appDatabase = connectDatabase(tempDir.absolutePath)
        val database = appDatabase.database

        dbWrite(database) {
            CheckHistoryTable.insert {
                it[monitorId] = "m1"
                it[timestamp] = Instant.now()
                it[success] = true
                it[responseTimeMs] = 42.0
                it[errorMessage] = null
            }
        }

        val rows = dbRead(database) { CheckHistoryTable.selectAll().toList() }
        rows.size shouldBe 1
        rows.first()[CheckHistoryTable.monitorId] shouldBe "m1"

        appDatabase.close()
        tempDir.deleteRecursively()
    }

    test("enables WAL journal mode, synchronous=NORMAL and a 5 s busy timeout on pooled connections") {
        val tempDir = Files.createTempDirectory("argos-db-wal").toFile()
        val appDatabase = connectDatabase(tempDir.absolutePath)

        dbRead(appDatabase.database) { pragma("journal_mode") } shouldBe "wal"
        dbRead(appDatabase.database) { pragma("synchronous") } shouldBe "1"
        dbRead(appDatabase.database) { pragma("busy_timeout") } shouldBe "5000"

        appDatabase.close()
        tempDir.deleteRecursively()
    }

    test("an unusable data directory fails with a message naming it, so the caller can degrade") {
        val blocker = Files.createTempFile("argos-not-a-dir", "").toFile()
        val dataDir = File(blocker, "data").absolutePath

        shouldThrowAny { connectDatabase(dataDir) }.message shouldContain dataDir

        blocker.delete()
    }

    test("close releases the connection pool") {
        val tempDir = Files.createTempDirectory("argos-db-close").toFile()
        val appDatabase = connectDatabase(tempDir.absolutePath)

        appDatabase.close()

        shouldThrowAny { dbRead(appDatabase.database) { CheckHistoryTable.selectAll().count() } }
        tempDir.deleteRecursively()
    }

    test("a fresh database is stamped with the current schema version") {
        val appDatabase = connectDatabase(freshDir())

        storedSchemaVersion(appDatabase) shouldBe SCHEMA_VERSION
        appDatabase.close()
    }

    test("a database from before schema versioning is migrated without losing history") {
        val dir = freshDir()
        connectDatabase(dir).also { first ->
            recordCheck(first.database, CheckHistoryEntry("m1", now, true, 1.0, null))
            // Shape of a v0.0.1-test database: history and heartbeat tables only
            transaction(first.database) { SchemaUtils.drop(SchemaVersionTable) }
            first.close()
        }

        val second = connectDatabase(dir)

        storedSchemaVersion(second) shouldBe SCHEMA_VERSION
        latestResults(second.database, "m1", 1) shouldHaveSize 1
        second.close()
    }

    test("the alert queue table of v0.1.0 and earlier is left in place, so rolling back to argos.jar.old keeps working") {
        val dir = freshDir()
        connectDatabase(dir).also { first ->
            transaction(first.database) { exec("CREATE TABLE pending_alert (id INTEGER PRIMARY KEY, subject TEXT NOT NULL)") }
            first.close()
        }

        val second = connectDatabase(dir)

        tableExists(second, "pending_alert") shouldBe true
        storedSchemaVersion(second) shouldBe SCHEMA_VERSION
        second.close()
    }

    test("a database written by a newer build is refused") {
        val dir = freshDir()
        connectDatabase(dir).also { first ->
            transaction(first.database) {
                SchemaVersionTable.deleteAll()
                SchemaVersionTable.insert { it[version] = SCHEMA_VERSION + 1 }
            }
            first.close()
        }

        shouldThrowAny { connectDatabase(dir) }.message shouldContain "newer"
    }
})
