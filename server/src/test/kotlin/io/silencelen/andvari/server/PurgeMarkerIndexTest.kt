package io.silencelen.andvari.server

import java.io.File
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The marks "Delete forever" leaves (spec 03 section 5.1) are read by vault: both branches of a pull's marks and a vault
 * purge's drop of them search the index `item_purges(vaultId, rev)`, so none of them reads the marks of other vaults.
 * The query plans of the statements the server runs are asserted on a fresh database (no statistics, as the server
 * runs) and again after ANALYZE over many marks spread across many vaults.
 */
class PurgeMarkerIndexTest {
    private val user = "owner-0"
    private val vaults = 40
    private val marksPerVault = 250
    private val granted = 3

    private val pullMarks = Items.PULL_MARKS_SQL
    private val dropMarks = Purge.DROP_MARKS_SQL

    private fun plan(c: Connection, sql: String, vararg args: Any?): List<String> =
        c.queryAll("EXPLAIN QUERY PLAN $sql", *args) { it.getString("detail") }

    private fun fill(c: Connection) {
        c.exec(
            """INSERT INTO users(userId,email,displayName,kdfSalt,kdfParams,verifier,wrappedUvk,identityPub,encryptedIdentitySeed,genesis,personalVaultId,role,createdAt,registeredVia)
               VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            user, "o@example.com", "O", "AAAA", "{}", "v", "AAAA", "AAAA", "AAAA", "AAAA", "v-0", "member", 1L, "enrol",
        )
        for (v in 0 until granted) {
            c.exec("INSERT INTO vaults(vaultId,type,rev,metaBlob,createdAt) VALUES(?,?,0,'AAAA',1)", "v-$v", if (v == 0) "personal" else "shared")
            c.exec("INSERT INTO grants(vaultId,userId,role,addedAt,wrappedVk,rev) VALUES(?,?,'owner',1,'AAAA',0)", "v-$v", user)
        }
        c.prepareStatement("INSERT INTO item_purges(itemId,vaultId,rev,purgedAt) VALUES(?,?,?,1)").use { ps ->
            for (v in 0 until vaults) {
                for (i in 0 until marksPerVault) {
                    ps.setString(1, "i-$v-$i"); ps.setString(2, "v-$v"); ps.setLong(3, (v * marksPerVault + i).toLong())
                    ps.addBatch()
                }
                ps.executeBatch()
            }
        }
    }

    private fun assertMarksSearchTheIndex(c: Connection, why: String) {
        val pull = plan(c, pullMarks, user, 5L, user, 5L, 5L)
        val above = Regex("""^SEARCH p USING (COVERING )?INDEX idx_item_purges_vault_rev \(vaultId=\? AND rev>\?\)$""")
        val atOrBelow = Regex("""^SEARCH p USING (COVERING )?INDEX idx_item_purges_vault_rev \(vaultId=\? AND rev<\?\)$""")
        assertEquals(1, pull.count { above.matches(it) }, "$why: the marks after the cursor search the index: $pull")
        assertEquals(1, pull.count { atOrBelow.matches(it) }, "$why: the marks of a renewed grant search the index: $pull")
        assertTrue(pull.none { it.startsWith("SCAN p") }, "$why: no branch scans the marks: $pull")
        val drop = plan(c, dropMarks, "v-1")
        val byVault = Regex("""^SEARCH item_purges USING (COVERING )?INDEX idx_item_purges_vault_rev \(vaultId=\?\)$""")
        assertEquals(1, drop.count { byVault.matches(it) }, "$why: a vault's purge finds its marks by the index: $drop")
        assertTrue(drop.none { it.startsWith("SCAN") }, "$why: a vault's purge scans no table: $drop")
    }

    @Test
    fun thePullsMarksAndAVaultsPurge_searchTheMarksByVault() {
        val path = File(TestKit.tempDir(), "andvari.db").path
        Db(path, durable = false).use { db ->
            db.read { assertMarksSearchTheIndex(it, "a fresh database") }
            db.tx { fill(it) }
            db.tx { c -> c.createStatement().use { it.execute("ANALYZE") } }
            db.read { assertMarksSearchTheIndex(it, "after ANALYZE over ${vaults * marksPerVault} marks in $vaults vaults") }
            // The statements answer what they answered before: the marks of the granted vaults above the cursor, and
            // the drop takes one vault's marks only.
            val served = db.read { c -> c.queryAll(pullMarks, user, 5L, user, 5L, 5L) { it.getString("itemId") } }
            assertEquals(granted * marksPerVault - 6, served.size)
            db.tx { c -> c.exec(dropMarks, "v-1") }
            assertEquals((vaults - 1).toLong() * marksPerVault, db.read { c -> c.count("SELECT COUNT(*) FROM item_purges") })
            assertEquals(0L, db.read { c -> c.count("SELECT COUNT(*) FROM item_purges WHERE vaultId='v-1'") })
        }
    }
}
