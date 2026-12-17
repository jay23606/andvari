package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The identity steps' table on an older release's database: the old command line's fixture database, made by an
 * earlier release's server (its README, "How the fixture was made"). This build's start makes the table on
 * it and changes nothing else that the baseline does not name, its rows survive, and the table is then used: a step
 * stored for the operator account is served with its account keys. A second start adds nothing. The fixture is copied;
 * the file itself is never opened.
 */
class IdentityStepsReleaseDatabaseTest {
    private val fixture: File = listOf(
        File("../tools/andvari-cli/src/test/resources/old-cli-state/server/andvari.db"),
        File("tools/andvari-cli/src/test/resources/old-cli-state/server/andvari.db"),
    ).firstOrNull { it.isFile } ?: error("the old command line's fixture database is not in this tree")

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    private fun users(path: String): List<String> = raw(path).use { c -> c.queryAll("SELECT userId FROM users ORDER BY userId") { it.getString(1) } }

    @Test
    fun theStartMakesTheTableOnTheReleaseDatabase_andAStepIsThenStoredAndServed() {
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        fixture.copyTo(File(path))
        val before = raw(path).use { c -> BaselineCatchUp.differences(c) }
        assertTrue("table identity_steps is missing" in before, "the release database has no identity steps' table: $before")
        val people = users(path)
        assertTrue(people.isNotEmpty(), "the fixture holds its accounts")

        val operator = Db(path, durable = false).use { db ->
            assertTrue("created table identity_steps" in db.addedAtStart, "the start made the table: ${db.addedAtStart}")
            val op = assertNotNull(db.read { c -> c.queryOne("SELECT userId FROM users WHERE role='operator'") { it.getString(1) } }, "the operator account")
            val step = Bytes.toB64(ByteArray(160) { (it * 7).toByte() })
            assertEquals(null, db.read { c -> accountKeys(c, op).identityStep }, "no step served before one is stored")
            assertTrue(db.tx { c -> storeStep(c, op, step, 1_800_000_000_000L) }, "the step is stored")
            assertFalse(db.tx { c -> storeStep(c, op, step + "A", 1_800_000_000_001L) }, "a second step is not stored")
            assertEquals(step, db.read { c -> accountKeys(c, op).identityStep }, "the stored step is served with the account keys, byte for byte")
            assertEquals(step, db.read { c -> storedStep(c, op) })
            assertEquals(1, db.read { c -> storedStepCount(c, op) })
            op
        }
        raw(path).use { c -> assertEquals(emptyList(), BaselineCatchUp.differences(c), "after the start the database is the baseline") }
        assertEquals(people, users(path), "every account of the release database is still there")
        Db(path, durable = false).use { db ->
            assertEquals(emptyList(), db.addedAtStart, "a second start adds nothing")
            assertEquals(1, db.read { c -> storedStepCount(c, operator) }, "and the step stays")
        }
    }
}
