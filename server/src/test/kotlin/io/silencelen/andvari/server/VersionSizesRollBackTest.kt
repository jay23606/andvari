package io.silencelen.andvari.server

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The stored lengths of kept versions are kept in a table of their own, `item_version_sizes`, never in a new column of a
 * table the build before knows, so that the build before starts on a database this build has run on: a roll-back of the
 * server stays possible (spec 02 section 5.1).
 *
 * **The build before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the table and
 * its index: the two were compared statement by statement with that build's `Db.kt` when this test was written, and they
 * differ by those two statements alone (the first test holds the derived schema to that). Its start-up step is
 * [BaselineCatchUp.differences] against that schema, the same code this build runs, which did not change with the table:
 * it takes a database as it is exactly when that list is empty, and does not look at tables it does not name. What it
 * writes is done here in SQL, statement for statement as its code runs them, none of it touching the new table. That the
 * check is the one both builds shipped is held by [RollBackCheckSourceTest].
 */
class VersionSizesRollBackTest {
    private val buildBefore: List<String> = Db.SCHEMA.filterNot { "item_version_sizes" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** The stored lengths, as (item, rev, length). */
    private fun stored(c: Connection): Set<KeptVersion> =
        c.queryAll("SELECT itemId, rev, size FROM item_version_sizes") { KeptVersion(it.getString(1), it.getLong(2), it.getLong(3)) }.toSet()

    /** The kept versions measured afresh, as (item, rev, length). */
    private fun measured(c: Connection): Set<KeptVersion> =
        c.queryAll("SELECT itemId, rev, LENGTH(blob) FROM item_versions") { KeptVersion(it.getString(1), it.getLong(2), it.getLong(3)) }.toSet()

    @Test
    fun theBuildBefore_isThisSchemaWithoutTheTableAndItsIndex() {
        val dropped = Db.SCHEMA.filter { it !in buildBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(
            listOf("CREATE TABLE item_version_sizes", "CREATE INDEX idx_item_version_sizes_vault ON item_version_sizes"),
            dropped,
        )
    }

    /**
     * A database this build ran on, with kept versions of a live item, an item in the trash and an item edited twice: the
     * build before takes it as it is. It then keeps a version, evicts one and cleans up a trashed item with its versions,
     * none of which writes a length. When this build starts again, its own start-up step finds nothing to add, every
     * stored length is that of a kept version and every kept version has its length, and the build before still takes
     * the database as it is.
     */
    @Test
    fun aDatabaseThisBuildRanOn_isTakenByTheBuildBefore_andWhatThatBuildWritesIsMeasuredWhenThisBuildReturns() {
        val clock = MutableClock(QuotaVersionsWorld.START)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var op: Me? = null
        var x = ""
        var y = ""
        var w = ""
        quotaVersionsRun(dir, clock, null) {
            op = this.op
            val a = member("a@example.com")
            val pv = a.personalVaultId
            x = uuid()
            y = uuid()
            w = uuid()
            save(a, pv, x, save(a, pv, x, 0, text('A', 100)), text('B', 150))
            delete(a, pv, y, save(a, pv, y, 0, text('C', 200)))
            val wRev = save(a, pv, w, save(a, pv, w, 0, text('W', 80)), text('W', 90))
            save(a, pv, w, wRev, text('V', 70))
        }

        raw(path).use { c ->
            assertEquals(measured(c), stored(c), "this build stored the length of every kept version")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes a database this build ran on")
            val now = clock.now()
            // As the build before writes: x's content kept as a version, then x's new content,
            val item = Items.byId(c, x)!!
            c.exec("INSERT OR REPLACE INTO item_versions(itemId,rev,blob,formatVersion,archivedAt) VALUES(?,?,?,?,?)", item.itemId, item.rev, item.blob, item.formatVersion, now)
            val rev = nextRev(c, "item", item.itemId, item.vaultId, now)
            c.exec("UPDATE items SET rev=?, updatedAt=?, blob=?, blobSize=? WHERE itemId=?", rev, now, "D".repeat(120), 120L, item.itemId)
            // the eviction of w's oldest version,
            c.exec("DELETE FROM item_versions WHERE itemId=? AND rev=(SELECT MIN(rev) FROM item_versions WHERE itemId=?)", w, w)
            // and its cleanup of the trashed y with its versions.
            c.exec("DELETE FROM item_versions WHERE itemId=?", y)
            c.exec("DELETE FROM item_version_files WHERE itemId=?", y)
            c.exec("DELETE FROM items WHERE itemId=?", y)
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before still takes the database after its writes")
        }

        quotaVersionsRun(dir, clock, op) {
            assertEquals(emptyList(), s.db.read { db -> BaselineCatchUp.differences(db) }, "this build finds its own layout")
            s.db.read { db -> assertEquals(measured(db), stored(db), "every kept version has its length, and no length outlives its version") }
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database again")
            assertEquals(measured(c), stored(c))
        }
    }
}
