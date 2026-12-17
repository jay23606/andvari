package io.silencelen.andvari.server

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A roll-back over the identity steps' table, shown as [SessionChainsRollBackTest] shows one: the start-up step of the
 * version before compares a database with its own schema and changes or refuses it only where
 * [BaselineCatchUp.differences] against that schema is not empty, and it does not look at a table it does not name. The
 * version before is this schema without the table (nothing else differs, checked first).
 */
class IdentityStepsRollBackTest {
    private val versionBefore: List<String> = Db.SCHEMA.filterNot { "identity_steps" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path").also {
        it.createStatement().use { st -> st.execute("PRAGMA foreign_keys=ON") }
    }

    @Test
    fun theVersionBefore_isThisSchemaWithoutTheTable() {
        assertEquals(listOf("CREATE TABLE identity_steps(userId TEXT PRIMARY KEY, step TEXT NOT NULL, storedAt INTEGER NOT NULL)"), Db.SCHEMA.filter { it !in versionBefore })
    }

    /** A database this build ran on, a step stored in it, is taken by the version before as it is, the step kept. */
    @Test
    fun aDatabaseThisBuildRanOn_withAStepStored_isTakenByTheVersionBeforeAsItIs() {
        val path = File(TestKit.tempDir(), "andvari.db").path
        Db(path, durable = false).use { db ->
            assertTrue(db.tx { c -> storeStep(c, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "c3RlcA", 1L) }, "a step stored")
        }
        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the version before takes the database as it is")
            assertEquals(1, c.queryOne("SELECT COUNT(*) FROM identity_steps") { it.getInt(1) }, "the step stays where the version before never reads it")
        }
    }

    /** A database the version before made gains the table at this build's start, keeps its rows, and stays the version before's. */
    @Test
    fun aDatabaseOfTheVersionBefore_gainsTheTableAtThisStart_andTheVersionBeforeStillTakesIt() {
        val path = File(TestKit.tempDir(), "andvari.db").path
        raw(path).use { c -> c.createStatement().use { st -> st.execute("PRAGMA journal_mode=WAL"); for (ddl in versionBefore) st.executeUpdate(ddl) } }
        raw(path).use { c ->
            assertEquals(listOf("table identity_steps is missing"), BaselineCatchUp.differences(c))
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore))
        }
        Db(path, durable = false).use { db -> assertEquals(listOf("created table identity_steps"), db.addedAtStart) }
        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c))
            assertEquals(emptyList(), BaselineCatchUp.differences(c, versionBefore), "the roll-back still takes it")
        }
    }
}
