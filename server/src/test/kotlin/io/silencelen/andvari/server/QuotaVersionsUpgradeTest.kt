package io.silencelen.andvari.server

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Counting history must hold on a database made before the change. Such a database holds kept versions and trashed
 * items that the change never saw being written: the build with the change starts on it without a new baseline marker
 * (the start-up step brings it up, spec 02 section 5.1, route 2 of the rule at `Db.SCHEMA`), and from its first answer
 * counts every one of those versions.
 *
 * The layout of the build before this change is derived as `FileKeepRollBackTest` derives the layout of the version
 * before it: the frozen baseline file, with the four changes made to it since, and the three tables added after it
 * (`session_chains` with its index, `item_version_files`, `attachment_released`) as `Db.SCHEMA` defines them. A database
 * at that layout is filled with every row a server wrote, its tables column by column, as `BaselineCatchUpTest` fills
 * its older databases.
 *
 * A database the changed build ran on must also stay one the build before can start on (a roll-back of the server
 * stays possible, as for the tables of kept files and of session chains), and what the build before writes there
 * (versions kept, evicted and cleaned up without any bookkeeping of the change) is counted exactly once the changed
 * build runs again.
 */
class QuotaVersionsUpgradeTest {
    private val frozen: String = javaClass.getResource("/baseline-history/onboarding-trust-1-before-decoy-requests.sql")!!.readText()

    private fun String.swap(from: String, to: String): String = replace(from, to).also { check(it != this) { "not in the frozen file: $from" } }

    private fun statements(sql: String): List<String> =
        sql.lines().filter { !it.trimStart().startsWith("--") }.joinToString("\n").split(";\n").map { it.trim().removeSuffix(";") }.filter { it.isNotEmpty() }

    /** The layout of the build before this change. */
    private val layoutBefore: List<String> by lazy {
        val beforeChains = frozen
            .swap("userId TEXT NOT NULL REFERENCES users(userId),\n     emailHash", "userId TEXT REFERENCES users(userId),\n     emailHash")
            .swap("     holdEndsAt INTEGER,\n     sealed TEXT\n   );", "     holdEndsAt INTEGER,\n     sealed TEXT,\n     commitHash TEXT,\n     cancelledAt INTEGER\n   );")
            .swap(
                "CREATE INDEX idx_recovery_requests_user ON recovery_requests(userId);\n",
                "CREATE INDEX idx_recovery_requests_user ON recovery_requests(userId);\nCREATE TABLE recovery_mailbox_values(\n     valueHash TEXT PRIMARY KEY,\n" +
                    "     emailHash TEXT NOT NULL,\n     expiresAt INTEGER NOT NULL\n   );\nCREATE INDEX idx_recovery_mailbox_values_email ON recovery_mailbox_values(emailHash);\n",
            )
            .swap(
                "CREATE INDEX idx_items_deleted_updated ON items(updatedAt) WHERE deleted=1;\n",
                "CREATE INDEX idx_items_deleted_updated ON items(updatedAt) WHERE deleted=1;\nCREATE INDEX idx_items_vault_live_size ON items(vaultId, deleted, blobSize);\n",
            )
        val chains = Db.SCHEMA.filter { "session_chains" in it }
        check(chains.size == 2) { "the session chains table and its index: $chains" }
        val files = Db.SCHEMA.filter { it.trimStart().startsWith("CREATE TABLE item_version_files(") || it.trimStart().startsWith("CREATE TABLE attachment_released(") }
        check(files.size == 2) { "the two tables of kept files: $files" }
        statements(beforeChains) + chains + files
    }

    /** The baseline marker the frozen file writes. */
    private val frozenMarker: String = Regex("VALUES\\('baseline','([^']+)'\\)").find(frozen)!!.groupValues[1]

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    private fun columnsOf(c: Connection, schema: String, table: String): List<String> =
        c.queryAll("PRAGMA $schema.table_info($table)") { it.getString("name") }

    /** A database at [path] in the layout before the change, holding every row of the database at [from] that the layout has room for. */
    private fun databaseBefore(from: String, path: String) {
        raw(path).use { c ->
            c.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                for (ddl in layoutBefore) st.executeUpdate(ddl)
                st.execute("ATTACH DATABASE '$from' AS src")
            }
            val tables = c.queryAll("SELECT name FROM main.sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'meta'") { it.getString(1) }
            c.createStatement().use { st ->
                for (t in tables) {
                    val have = columnsOf(c, "src", t).toSet()
                    val names = columnsOf(c, "main", t).filter { it in have }.joinToString(",")
                    if (names.isNotEmpty()) st.executeUpdate("INSERT INTO main.$t($names) SELECT $names FROM src.$t")
                }
                st.executeUpdate("INSERT OR REPLACE INTO main.meta SELECT * FROM src.meta WHERE key<>'baseline'")
            }
        }
    }

    /** What [populate] made: the people, and the items with their revs. */
    private class Made(
        val op: Me, val a: Me, val b: Me, val vault: String,
        val x: String, val xFirstRev: Long, val y: String, val z: String, val w: String,
    )

    /**
     * A server writes, into [dir]: a's own item x (100, then 150: one kept version of 100), item y (200, in the trash),
     * item z (50, live) with a file of 64 bytes; and in a's shared vault, b's item w (80, then 90: one kept version of
     * 80). a stores 290 live, 380 in versions and 64 in files. b owns nothing it stores.
     */
    private fun populate(dir: File, clock: MutableClock): Made {
        var made: Made? = null
        quotaVersionsRun(dir, clock, null) {
            val a = member("a@example.com")
            val b = member("b@example.com")
            val pv = a.personalVaultId
            val x = uuid()
            val y = uuid()
            val z = uuid()
            val w = uuid()
            val xFirstRev = save(a, pv, x, 0, text('A', 100))
            save(a, pv, x, xFirstRev, text('B', 150))
            delete(a, pv, y, save(a, pv, y, 0, text('C', 200)))
            save(a, pv, z, 0, text('E', 50))
            val (up, _) = send(a, pv, z, 64)
            assertEquals(200, up.status.value, "the upload is taken")
            val v = sharedVault(a, b)
            save(b, v, w, save(b, v, w, 0, text('W', 80)), text('W', 90))
            made = Made(op, a, b, v, x, xFirstRev, y, z, w)
        }
        return made!!
    }

    @Test
    fun aDatabaseMadeBeforeTheChange_withKeptVersions_startsOnThisBuild_andCountsEveryVersion() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val current = TestKit.tempDir()
        val m = populate(current, clock)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        databaseBefore(File(current, "andvari.db").path, path)

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, layoutBefore), "the database is in the layout before the change")
            // A version the build before kept for x, which this build never saw written: older than x's other version.
            c.exec(
                "INSERT INTO item_versions(itemId,rev,blob,formatVersion,archivedAt) VALUES(?,?,?,2,?)",
                m.x, m.xFirstRev - 1, "H".repeat(333), clock.now(),
            )
            val left = BaselineCatchUp.differences(c)
            assertTrue(left.all { it.endsWith(" is missing") }, "the change only adds to the layout (a table, column or index): $left")
        }
        assertEquals(frozenMarker, Db.BASELINE, "the change keeps the baseline marker: the start-up step brings older databases up")

        val live = 150L + 50 + 90
        val kept = 100L + 333 + 200 + 80
        val files = 64L
        quotaVersionsRun(dir, clock, m.op) {
            adopt(m.a, m.b)
            assertEquals(emptyList(), s.db.read { BaselineCatchUp.differences(it) }, "after the start the database has the layout of this build")
            assertCount(m.a, live + kept + files, "a, on the database made before the change")
            assertCount(m.b, 0, "b, on the database made before the change")

            // The bookkeeping holds from there on: a move to the trash gives nothing back; delete forever gives back exactly y's version.
            delete(m.a, m.a.personalVaultId, m.z, storedRow(m.z)!!.rev)
            assertCount(m.a, live + kept + files, "after z went to the trash")
            assertEquals(200, deleteForever(m.a, m.y).status.value)
            assertCount(m.a, live + kept + files - 200, "after y was deleted forever")
        }
        Db(path, durable = false).use { db ->
            assertEquals(emptyList(), db.addedAtStart, "a second start adds nothing")
            assertEquals(
                db.read { QuotaVersionsWorld.storedBytes(it, m.a.userId) },
                db.read { QuotaVersionsSeam.countedBytes(it, m.a.userId) },
                "a second start counts the same",
            )
        }
    }

    @Test
    fun aDatabaseThisBuildRanOn_staysOneTheBuildBeforeTakes_andWhatThatBuildWritesIsCountedWhenThisBuildReturns() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val dir = TestKit.tempDir()
        val m = populate(dir, clock)
        val path = File(dir, "andvari.db").path

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, layoutBefore), "the build before starts on a database this build ran on")
            val now = clock.now()
            // As the build before writes, statement for statement, none of it knowing the change's bookkeeping:
            // an update of x (its content kept as a version, then the new content of 120),
            val x = Items.byId(c, m.x)!!
            c.exec("INSERT OR REPLACE INTO item_versions(itemId,rev,blob,formatVersion,archivedAt) VALUES(?,?,?,?,?)", x.itemId, x.rev, x.blob, x.formatVersion, now)
            val rev = nextRev(c, "item", x.itemId, x.vaultId, now)
            c.exec("UPDATE items SET rev=?, updatedAt=?, blob=?, blobSize=? WHERE itemId=?", rev, now, "D".repeat(120), 120L, x.itemId)
            // the eviction of w's version,
            c.exec("DELETE FROM item_versions WHERE itemId=?", m.w)
            // and its cleanup of the trashed y with its versions.
            c.exec("DELETE FROM item_versions WHERE itemId=?", m.y)
            c.exec("DELETE FROM item_version_files WHERE itemId=?", m.y)
            c.exec("DELETE FROM items WHERE itemId=?", m.y)
        }

        quotaVersionsRun(dir, clock, m.op) {
            adopt(m.a, m.b)
            val live = 120L + 50 + 90
            val kept = 100L + 150
            assertCount(m.a, live + kept + 64, "a, once this build runs again after the build before")
            assertCount(m.b, 0, "b, once this build runs again after the build before")
        }
    }
}
