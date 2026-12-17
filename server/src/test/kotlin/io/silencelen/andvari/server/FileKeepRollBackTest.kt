package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Keeping files (spec 02 sections 6 and 7) adds two tables, `item_version_files` and `attachment_released`, so that a
 * server of the version before still starts on a database this one has run on: a roll-back of the server stays possible.
 * The version before does not know the tables, so it never writes them: it evicts versions without touching their file
 * lists, names a released file again without clearing its release row, and drops attachment rows (on a delete, and in
 * its own hourly sweep) without dropping their release rows. When this build runs again, none of what it left may keep a
 * file forever, take a day from a file, or leave a row without its file.
 *
 * The version before is modelled as [SessionChainsRollBackTest] models it: its start-up step takes a database as it is
 * exactly when [BaselineCatchUp.differences] against its schema is empty. What it writes is done here in SQL, statement
 * for statement as its code runs them ([VersionBefore]).
 */
class FileKeepRollBackTest {
    private val hour = Clock.HOUR_MS
    private val day = Clock.DAY_MS

    private val oldest: String = javaClass.getResource("/baseline-history/onboarding-trust-1-before-decoy-requests.sql")!!.readText()

    /** The baseline of 17 November 2026: the frozen file with the four changes made to it since, as [SessionChainsRollBackTest] derives it. */
    private val beforeChains: String = oldest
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

    private fun String.swap(from: String, to: String): String = replace(from, to).also { check(it != this) { "not in the frozen file: $from" } }

    private fun statements(sql: String): List<String> =
        sql.lines().filter { !it.trimStart().startsWith("--") }.joinToString("\n").split(";\n").map { it.trim().removeSuffix(";") }.filter { it.isNotEmpty() }

    /** The schema of the version before: that baseline and the session chains table with its index. */
    private val versionBefore: List<String> by lazy {
        val chains = Db.SCHEMA.filter { "session_chains" in it }
        check(chains.size == 2) { "the session chains table and its index: $chains" }
        statements(beforeChains) + chains
    }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path").also {
        it.createStatement().use { st -> st.execute("PRAGMA foreign_keys=ON") }
    }

    /** File lists of versions that are gone from `item_versions`. */
    private fun staleFileLists(db: Connection): Long =
        db.count(
            "SELECT COUNT(*) FROM item_version_files f WHERE NOT EXISTS " +
                "(SELECT 1 FROM item_versions v WHERE v.itemId=f.itemId AND v.rev=f.rev)",
        )

    /** Release rows whose attachment row is gone. */
    private fun orphanedReleaseRows(db: Connection): Long =
        db.count("SELECT COUNT(*) FROM attachment_released WHERE attachmentId NOT IN (SELECT attachmentId FROM attachments)")

    private fun releaseTime(db: Connection, id: String): Long? =
        db.queryOne("SELECT releasedAt FROM attachment_released WHERE attachmentId=?", id) { it.getLong(1) }

    private fun FileKeepWorld.releaseTime(f: SentFile): Long? = s.db.read { db -> releaseTime(db, f.id) }

    private fun FileKeepWorld.fileListRows(itemId: String, rev: Long): Long =
        s.db.read { db -> db.count("SELECT COUNT(*) FROM item_version_files WHERE itemId=? AND rev=?", itemId, rev) }

    private fun FileKeepWorld.versionRows(itemId: String, rev: Long): Long =
        s.db.read { db -> db.count("SELECT COUNT(*) FROM item_versions WHERE itemId=? AND rev=?", itemId, rev) }

    /** The version before would start on this database as it is. */
    private fun FileKeepWorld.assertTheVersionBeforeTakesIt(why: String) {
        assertEquals(emptyList(), s.db.read { db -> BaselineCatchUp.differences(db, versionBefore) }, "$why: the version before takes the database")
    }

    /** Every file in the blob directory has its attachment row: no file is left on disk that nothing can reach. */
    private fun FileKeepWorld.assertEveryFileHasItsRow(why: String) {
        val rows = s.db.read { db -> db.queryAll("SELECT attachmentId FROM attachments") { it.getString(1) } }.toSet()
        val names = File(s.config.blobDir).listFiles()?.map { it.name } ?: emptyList()
        assertEquals(emptyList(), names.filter { it !in rows }, "$why: every file on disk has its row")
    }

    /**
     * What the version before writes, statement for statement as its code runs them. It knows neither new table: it keeps
     * a version without a file list, deletes an item's attachment rows when it deletes the item, and its hourly sweep
     * removes every file older than a day that the live item does not name.
     */
    private object VersionBefore {
        /** Its keeping of the current version of [itemId]: the blob only; the oldest past the kept number goes. */
        fun archive(db: Connection, itemId: String, nowMs: Long) {
            val cur = Items.byId(db, itemId)!!
            val blob = cur.blob ?: return
            db.exec("INSERT OR REPLACE INTO item_versions(itemId,rev,blob,formatVersion,archivedAt) VALUES(?,?,?,?,?)", itemId, cur.rev, blob, cur.formatVersion, nowMs)
            db.exec(
                "DELETE FROM item_versions WHERE itemId=? AND rev NOT IN (SELECT rev FROM item_versions WHERE itemId=? ORDER BY rev DESC LIMIT ?)",
                itemId, itemId, Items.VERSIONS_KEPT,
            )
        }

        /** An applied put of [itemId] naming [ids]. */
        fun put(db: Connection, itemId: String, ids: List<String>, blob: String, nowMs: Long) {
            val cur = Items.byId(db, itemId)!!
            archive(db, itemId, nowMs)
            val rev = nextRev(db, "item", itemId, cur.vaultId, nowMs)
            db.exec(
                "UPDATE items SET rev=?, updatedAt=?, deleted=0, conflict=0, formatVersion=?, attachmentIds=?, blob=?, blobSize=? WHERE itemId=?",
                rev, nowMs, cur.formatVersion, encodeIds(ids), blob, blob.length.toLong(), itemId,
            )
        }

        /** An applied delete of [itemId]: the tombstone, and the item's attachment rows dropped. Returns the ids to unlink. */
        fun delete(db: Connection, itemId: String, nowMs: Long): List<String> {
            val cur = Items.byId(db, itemId)!!
            archive(db, itemId, nowMs)
            val rev = nextRev(db, "item", itemId, cur.vaultId, nowMs)
            db.exec("UPDATE items SET rev=?, updatedAt=?, deleted=1, conflict=0, blob=NULL, blobSize=0, attachmentIds='[]' WHERE itemId=?", rev, nowMs, itemId)
            val ids = db.queryAll("SELECT attachmentId FROM attachments WHERE itemId=?", itemId) { it.getString(1) }
            if (ids.isNotEmpty()) db.exec("DELETE FROM attachments WHERE itemId=?", itemId)
            return ids
        }

        /** After its transaction: the files of [ids] whose rows are gone leave the disk. */
        fun unlink(s: Services, ids: Collection<String>) {
            val alive = s.db.read { db -> ids.filter { s.attachments.rowById(db, it) != null }.toSet() }
            ids.filter { it !in alive }.forEach { s.attachments.file(it).delete() }
        }

        /**
         * Its upload of a new file [id] for [itemId] in [vaultId] at [nowMs]: the file on disk holds the ciphertext, the row
         * the header, size and digest of it, as its store writes them. It knows no release rows.
         */
        fun upload(s: Services, id: String, itemId: String, vaultId: String, body: ByteArray, nowMs: Long) {
            val header = body.copyOfRange(0, 24)
            val cipher = body.copyOfRange(24, body.size)
            val sha = sha256Hex(cipher)
            s.db.tx { db ->
                db.exec(
                    "INSERT INTO attachments(attachmentId,itemId,vaultId,size,sha256,header,createdAt) VALUES(?,?,?,?,?,?,?)",
                    id, itemId, vaultId, cipher.size.toLong(), sha, Bytes.toB64(header), nowMs,
                )
            }
            s.attachments.file(id).writeBytes(cipher)
        }

        /** Its hourly sweep: a file older than its day (the same length) that the live item does not name goes. */
        fun sweep(s: Services) {
            val cutoff = s.clock.now() - FileKeepSeam.graceMs(s)
            val gone = s.db.tx { db ->
                db.queryAll("SELECT attachmentId, itemId FROM attachments WHERE createdAt < ?", cutoff) { it.getString(1) to it.getString(2) }
                    .filter { (aid, itemId) ->
                        db.queryOne("SELECT attachmentIds FROM items WHERE itemId=? AND deleted=0", itemId) { decodeIds(it.getString(1)) }?.contains(aid) != true
                    }
                    .map { (aid, _) -> db.exec("DELETE FROM attachments WHERE attachmentId=?", aid); aid }
            }
            unlink(s, gone)
        }
    }

    /**
     * A database this build ran on, with rows in both tables: the version before takes it as it is, writes to it as it
     * does, and this build takes it back as it is (nothing to add) and tidies up after it at its next file sweep.
     */
    @Test
    fun aDatabaseThisBuildRanOn_isTakenByTheVersionBefore_andTakenBackAsItIs() {
        // The schema of the version before differs from this baseline by the two tables alone.
        val fresh = File(TestKit.tempDir(), "andvari.db").path
        raw(fresh).use { c ->
            c.createStatement().use { st -> for (ddl in versionBefore) st.executeUpdate(ddl) }
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore))
            assertEquals(
                listOf(
                    "table item_version_files is missing", "table item_version_sizes is missing", "table vault_log_cuts is missing", "table attachment_released is missing", "table item_purges is missing",
                    "table instance_card_accepts is missing", "table device_link_kems is missing", "table recovery_request_kems is missing", "table identity_steps is missing", "index idx_item_version_sizes_vault is missing", "index idx_item_purges_vault_rev is missing",
                ),
                BaselineCatchUp.differences(c),
            )
        }

        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        val clock = MutableClock(1_800_000_000_000L)
        val before = TestKit.services(TestKit.config(dir), clock = clock)
        lateinit var released: SentFile
        lateinit var kept: SentFile
        lateinit var releasedItem: String
        lateinit var keptItem: String
        testApplication {
            application { andvariModule(before) }
            Flow.finishSetup(client, before)
            with(FileKeepWorld(before, clock, client)) {
                val me = member("me@example.com")
                val pv = me.personalVaultId
                releasedItem = uuid()
                keptItem = uuid()
                released = send(me, pv, releasedItem, 1)
                kept = send(me, pv, keptItem, 2)
                put(me, pv, releasedItem, listOf(released), base = 0)
                val keptRev = put(me, pv, keptItem, listOf(kept), base = 0).newItemRev!!
                later(2 * day)
                // One file released by the eviction of the version that named it, one kept by a version's file list.
                repeat(FileKeepSeam.versionsKept + 1) { assertEquals("applied", put(me, pv, releasedItem, emptyList(), base = rev(releasedItem)).status) }
                assertEquals("applied", put(me, pv, keptItem, emptyList(), base = keptRev).status)
            }
        }
        before.db.close()

        raw(path).use { c ->
            assertEquals(clock.now(), releaseTime(c, released.id), "this build released the file")
            assertEquals(1L, c.count("SELECT COUNT(*) FROM item_version_files WHERE attachmentIds LIKE ?", "%${kept.id}%"), "a kept version's file list")
            assertEquals(emptyList(), BaselineCatchUp.differences(c), "this build's own baseline")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the roll-back: the version before takes it as it is")

            // The version before at work: a put names the released file again, a delete drops the other file's row.
            VersionBefore.put(c, releasedItem, listOf(released.id), "QUJD", clock.now())
            val dropped = VersionBefore.delete(c, keptItem, clock.now())
            assertEquals(listOf(kept.id), dropped)
            File(File(dir, "blobs"), kept.id).delete()
            assertEquals(1L, staleFileLists(c), "its put evicted a version and left that version's file list")
            assertEquals(clock.now(), releaseTime(c, released.id), "it leaves the release row of the file it named again")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "what it writes changes nothing it would refuse")
        }

        clock.advance(hour)
        val after = TestKit.services(TestKit.config(dir), clock = clock)
        try {
            assertEquals(emptyList(), after.db.addedAtStart, "back on this build: the start adds nothing")
            after.db.read { c -> assertEquals(emptyList(), BaselineCatchUp.differences(c)) }
            FileKeepSeam.sweepFiles(after)
            after.db.read { c ->
                assertEquals(0L, staleFileLists(c), "the sweep drops the file lists of versions that are gone")
                assertEquals(0L, orphanedReleaseRows(c), "no release row is left without its attachment row")
                assertNull(releaseTime(c, released.id), "the release row of a file the live item names again is cleared")
            }
            assertFileKept(after, released, "named again by the live item")
            assertRowsHaveFiles(after, "after the sweep")
        } finally {
            after.db.close()
        }
    }

    /**
     * The version before evicts a version and leaves its file list. That list names nothing: an edit on this build before
     * any sweep releases nothing through it, the files go a day after their upload as if nothing had kept them, and the
     * sweep drops the list.
     */
    @Test
    fun aFileListTheVersionBeforeLeft_keepsNoFile() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val edited = uuid()
        val untouched = uuid()
        val fileE = send(me, pv, edited, 3)
        val fileU = send(me, pv, untouched, 4)
        val revE = put(me, pv, edited, listOf(fileE), base = 0).newItemRev!!
        val revU = put(me, pv, untouched, listOf(fileU), base = 0).newItemRev!!
        later(hour)
        // This build: a put drops each file; the version that names it is kept with its file list.
        assertEquals("applied", put(me, pv, edited, emptyList(), base = revE).status)
        assertEquals("applied", put(me, pv, untouched, emptyList(), base = revU).status)
        assertEquals(1L, fileListRows(edited, revE))
        assertEquals(1L, fileListRows(untouched, revU))

        // The version before: its own puts evict those versions; their file lists stay. Its sweep keeps the files (a day has not passed).
        later(hour)
        assertTheVersionBeforeTakesIt("before its run")
        s.db.tx { db ->
            repeat(FileKeepSeam.versionsKept) {
                VersionBefore.put(db, edited, emptyList(), "T2xk", clock.now())
                VersionBefore.put(db, untouched, emptyList(), "T2xk", clock.now())
            }
        }
        VersionBefore.sweep(s)
        assertEquals(0L, versionRows(edited, revE), "the version that named the file was evicted")
        assertEquals(0L, versionRows(untouched, revU), "the version that named the file was evicted")
        assertEquals(1L, fileListRows(edited, revE), "its file list stays")
        assertEquals(1L, fileListRows(untouched, revU), "its file list stays")
        assertKept(fileE, "less than a day old, under the version before")
        assertKept(fileU, "less than a day old, under the version before")

        // Back on this build: an edit of one item, before any sweep. The stale list named nothing, so nothing is released.
        later(hour)
        assertEquals("applied", put(me, pv, edited, emptyList(), base = rev(edited)).status)
        assertNull(releaseTime(fileE), "a file list whose version is gone named nothing: the edit released nothing")

        // Past the day from their upload: both go; the stale lists are gone.
        later(grace - 2 * hour); sweep()
        assertGone(fileE, "a day after its upload, after an edit on this build: no stale file list keeps it")
        assertGone(fileU, "a day after its upload: no stale file list keeps it")
        assertEquals(0L, fileListRows(edited, revE), "the stale file list is dropped")
        assertEquals(0L, fileListRows(untouched, revU), "the stale file list is dropped by the sweep")
        assertEquals(0L, s.db.read { db -> staleFileLists(db) }, "no file list is left without its version")
        assertEveryRowHasItsFile("after the sweep")
        assertEveryFileHasItsRow("after the sweep")
    }

    /**
     * This build released a file; the version before names it again on the live item and leaves the release row. Back
     * on this build the file is kept however long ago that release was, and its release row is cleared.
     */
    @Test
    fun aReleaseRowTheVersionBeforeLeft_neverTakesAFileTheLiveItemNamesAgain() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 5)
        put(me, pv, x, listOf(f), base = 0)
        later(2 * day)
        // This build: the put that drops the file and the kept number after it evict its version: it is released now.
        repeat(FileKeepSeam.versionsKept + 1) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        val releasedAt = clock.now()
        assertEquals(releasedAt, releaseTime(f), "this build released the file")

        // The version before: a put names the file again; its sweep keeps it; the release row stays as it was.
        later(hour)
        assertTheVersionBeforeTakesIt("before its run")
        s.db.tx { db -> VersionBefore.put(db, x, listOf(f.id), "TmV3", clock.now()) }
        VersionBefore.sweep(s)
        assertKept(f, "named by the live item, under the version before")
        assertEquals(releasedAt, releaseTime(f), "the version before leaves the release row")

        // Back on this build, past any grace from that release.
        later(grace + hour); sweep()
        assertKept(f, "a day past the old release, named by the live item")
        assertNull(releaseTime(f), "the release row of a file named again is cleared")
        later(3 * day); sweep()
        assertKept(f, "days later, named by the live item")
        assertDownloads(me, f, "named again")
        assertEveryRowHasItsFile("after the sweeps")
    }

    /**
     * The version before's sweep removes a released file, its row and its file, and leaves the release row. Back on this
     * build the sweep runs without fault and drops that release row.
     */
    @Test
    fun aReleaseRowWhoseFileTheVersionBeforeRemoved_isDroppedByTheSweep() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 6)
        put(me, pv, x, listOf(f), base = 0)
        later(2 * day)
        repeat(FileKeepSeam.versionsKept + 1) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        assertEquals(clock.now(), releaseTime(f), "this build released the file")

        // The version before: its sweep removes the file (older than a day, not named by the live item), row and file.
        later(hour)
        assertTheVersionBeforeTakesIt("before its run")
        VersionBefore.sweep(s)
        assertGone(f, "removed by the version before's sweep")
        assertNotNull(releaseTime(f), "the version before leaves the release row")

        // Back on this build.
        later(hour); sweep()
        assertNull(releaseTime(f), "a release row whose attachment row is gone is dropped")
        assertEquals(0L, s.db.read { db -> orphanedReleaseRows(db) }, "no release row is left without its attachment row")
        later(hour); sweep()
        assertEveryRowHasItsFile("after the sweeps")
        assertEveryFileHasItsRow("after the sweeps")
    }

    /**
     * A release row with an early time is left in place while a kept version names the file (planted here: no route
     * leaves one, since every change clears the release row of a file still named, but a release must never trust it).
     * When the version is evicted the file is released again, and that release replaces the early row: the file keeps a
     * full day from the new release.
     */
    @Test
    fun anEarlyReleaseRow_isReplacedByTheNextRelease_andTheFileKeepsAFullDay() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 7)
        val uploadedAt = clock.now()
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        repeat(FileKeepSeam.versionsKept) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        assertTrue(versions(me, x).any { it.first == namedRev }, "the version that names the file is the oldest kept")
        assertNull(releaseTime(f), "a file a kept version names has no release row")
        s.db.tx { db -> db.exec("INSERT INTO attachment_released(attachmentId,releasedAt) VALUES(?,?)", f.id, uploadedAt) }

        // This build: the next put evicts the version, and releases the file now.
        later(hour)
        assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status)
        assertFalse(versions(me, x).any { it.first == namedRev }, "the version that named the file was evicted")
        val releasedAt = clock.now()
        assertEquals(releasedAt, releaseTime(f), "the new release replaces the early row")

        later(grace - hour); sweep()
        assertKept(f, "23 hours after its release, whatever the early row said")
        later(2 * hour); sweep()
        assertGone(f, "25 hours after its release")
        assertNull(releaseTime(f), "the sweep that removes the file removes its release row")
        assertEveryRowHasItsFile("after the sweep")
    }

    /**
     * This build released a file; the version before's sweep removed its row and file and left the release row. The same
     * id is then sent again: the new row clears any release row for that id, so the fresh upload keeps a full day from
     * the upload (never the old release's time), a put naming it is applied, and it downloads.
     */
    @Test
    fun aFileSentAgainUnderAnIdWithAnOldReleaseRow_keepsAFullDayFromItsUpload() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 10)
        put(me, pv, x, listOf(f), base = 0)
        later(2 * day)
        repeat(FileKeepSeam.versionsKept + 1) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        val releasedAt = clock.now()
        assertEquals(releasedAt, releaseTime(f), "this build released the file")

        // The version before: its sweep removes the file, row and file, and leaves the release row; it runs for a day.
        later(hour)
        assertTheVersionBeforeTakesIt("before its run")
        VersionBefore.sweep(s)
        assertGone(f, "removed by the version before's sweep")
        assertEquals(releasedAt, releaseTime(f), "the version before leaves the release row")
        later(grace)

        // The same id is sent again: a new row, whose day runs from now.
        val fresh = send(me, pv, x, 10, id = f.id)
        assertNull(releaseTime(fresh), "a new attachment row clears any release row for its id")
        later(hour); sweep()
        assertKept(fresh, "an hour after it was sent again, whatever the old release said")
        later(grace - 2 * hour); sweep()
        assertKept(fresh, "23 hours after it was sent again")

        // A put names it; it stays and downloads.
        assertEquals("applied", put(me, pv, x, listOf(fresh), base = rev(x)).status, "the put naming the file sent again")
        later(grace + hour); sweep()
        assertKept(fresh, "named by the live item")
        assertDownloads(me, fresh, "sent again and named")
        assertEveryRowHasItsFile("after the sweeps")
        assertEveryFileHasItsRow("after the sweeps")
    }

    /**
     * As above, but the same id is sent again while the version before still runs: its upload writes the row and the
     * file and leaves the old release row in place. Back on this build the file keeps a full day from that upload, a put
     * naming it is applied, and it downloads.
     */
    @Test
    fun aFileTheVersionBeforeTookAgainUnderAnIdWithAnOldReleaseRow_keepsAFullDayFromItsUpload() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 11)
        put(me, pv, x, listOf(f), base = 0)
        later(2 * day)
        repeat(FileKeepSeam.versionsKept + 1) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        val releasedAt = clock.now()
        assertEquals(releasedAt, releaseTime(f), "this build released the file")

        // The version before: its sweep removes the file, row and file, and leaves the release row; a day later the same
        // id is sent to it again.
        later(hour)
        assertTheVersionBeforeTakesIt("before its run")
        VersionBefore.sweep(s)
        assertGone(f, "removed by the version before's sweep")
        later(grace)
        VersionBefore.upload(s, f.id, x, pv, f.bytes, clock.now())
        assertKept(f, "taken again by the version before")
        assertEquals(releasedAt, releaseTime(f), "the version before leaves the old release row")

        // Back on this build.
        later(hour); sweep()
        assertKept(f, "an hour after it was sent again, whatever the old release said")
        later(grace - 2 * hour); sweep()
        assertKept(f, "23 hours after it was sent again")

        assertEquals("applied", put(me, pv, x, listOf(f), base = rev(x)).status, "the put naming the file sent again")
        later(grace + hour); sweep()
        assertKept(f, "named by the live item")
        assertDownloads(me, f, "sent again and named")
        assertEveryRowHasItsFile("after the sweeps")
        assertEveryFileHasItsRow("after the sweeps")
    }

    /**
     * A tombstone the version before made: its last version kept without a file list, the tombstone naming nothing, the
     * item's attachment rows dropped and their files removed. This build's sweep and its cleanup of the tombstone run
     * without fault, leave no release row for a file whose row is gone, and leave no row without its file and no file
     * without its row.
     */
    @Test
    fun aTombstoneTheVersionBeforeMade_isTidiedUp_withNoRowWithoutItsFile() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val live = send(me, pv, x, 8)
        val older = send(me, pv, x, 9)
        val firstRev = put(me, pv, x, listOf(live, older), base = 0).newItemRev!!
        assertEquals("applied", put(me, pv, x, listOf(live), base = firstRev).status)
        assertEquals(1L, fileListRows(x, firstRev), "the kept version names both files")
        later(2 * day)

        // The version before deletes the item.
        assertTheVersionBeforeTakesIt("before its run")
        val dropped = s.db.tx { db -> VersionBefore.delete(db, x, clock.now()) }
        VersionBefore.unlink(s, dropped)
        assertEquals(setOf(live.id, older.id), dropped.toSet())
        val tomb = assertNotNull(item(x))
        assertTrue(tomb.deleted, "the version before's tombstone")
        assertEquals(emptyList(), tomb.attachmentIds)
        assertGone(live, "the version before dropped the rows of a deleted item's files")
        assertGone(older, "the version before dropped the rows of a deleted item's files")

        // Back on this build.
        later(hour); sweep()
        assertEquals(0L, s.db.read { db -> db.count("SELECT COUNT(*) FROM attachment_released") }, "no release row for a file whose row is gone")
        assertEveryRowHasItsFile("after the sweep")
        assertEveryFileHasItsRow("after the sweep")

        // The janitor's cleanup of the tombstone, past its retention.
        later(FileKeepSeam.tombstoneRetentionMs + day)
        FileKeepSeam.cleanTombstones(s, clock.now())
        assertNull(item(x), "the cleanup removed the tombstone")
        assertEquals(0L, s.db.read { db -> db.count("SELECT COUNT(*) FROM item_version_files WHERE itemId=?", x) }, "and every file list of the item")
        assertEquals(0L, s.db.read { db -> db.count("SELECT COUNT(*) FROM attachment_released") }, "the cleanup releases no file whose row is gone")
        later(hour); sweep()
        assertEveryRowHasItsFile("after the cleanup and the sweep")
        assertEveryFileHasItsRow("after the cleanup and the sweep")
    }
}
