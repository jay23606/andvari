package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import java.io.File
import java.sql.Connection
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A database made before the change (the same `onboarding-trust-1` baseline, without what the change adds to store
 * the cut-offs) that already holds removed and departed members starts on this build: the start-up step brings it up,
 * every cut-off member's stored cut-off is what today's reading of the log gives, and every member's log fetch answers
 * byte for byte as it did before the upgrade.
 *
 * The older database is built the way `BaselineCatchUpTest` builds one: its statements run on a new file in
 * write-ahead mode (a database whose header does not say so is a put-back copy, which the start refuses), then every
 * row of a database the current build wrote is copied into the columns the older one has.
 *
 * Change an assertion only with a written security review.
 */
class LogBoundUpgradeTest {
    /** One member's log fetch: who, which vault, the cut-off today's reading gives (null: none), and the answers before. */
    private class Seen(val userId: String, val deviceId: String, val email: String, val vaultId: String, val cut: Long?, val answers: Map<String, String>)

    private fun columnsOf(c: Connection, schema: String, table: String): List<String> =
        c.queryAll("PRAGMA $schema.table_info($table)") { it.getString("name") }

    /** A database at [path] made from the older [schema], holding every row of the database at [from] it has columns for. */
    private fun olderDatabase(schema: List<String>, from: String, path: String) = rawDb(path) { c ->
        c.createStatement().use { st ->
            st.execute("PRAGMA journal_mode=WAL")
            for (ddl in schema) st.executeUpdate(ddl)
            st.execute("ATTACH DATABASE '$from' AS src")
        }
        val tables = c.queryAll("SELECT name FROM main.sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'") { it.getString(1) }
        c.createStatement().use { st ->
            for (t in tables) {
                val theirs = columnsOf(c, "src", t).toSet()
                val names = columnsOf(c, "main", t).filter { it in theirs }.joinToString(",")
                if (names.isEmpty()) continue
                st.executeUpdate("INSERT OR REPLACE INTO main.$t($names) SELECT $names FROM src.$t")
            }
            st.execute("DETACH DATABASE src")
        }
    }

    /** The answers a member's log fetch gives: from the genesis, and after the first entry. */
    private suspend fun LogBoundWorld.answersOf(token: String, vaultId: String, me: Me): Map<String, String> {
        val all = fetch(me, vaultId, token = token)
        val tail = fetch(me, vaultId, 0, token = token)
        return mapOf("status" to "${all.status.value} ${tail.status.value}", "all" to all.bodyAsText(), "after 0" to tail.bodyAsText())
    }

    @Test fun aDatabaseWithRemovedAndDepartedMembers_startsWithTheirCutOffsStored_andAnswersAsBefore() {
        val current = TestKit.tempDir("log-bound-current")
        val seen = ArrayList<Seen>()
        logBoundTest(TestKit.config(dir = current)) {
            val x = exits()
            role(x.v, x.churn)
            // A second vault, deleted and in its grace, with a member its delete revoked: that member reads the whole log.
            val eve = member("eve@example.com")
            val v2 = vault(x.owner)
            add(v2, eve)
            delete(v2)
            val who = x.cutOff.map { it to x.v.vaultId } + listOf(x.owner to x.v.vaultId, x.churn to x.v.vaultId, eve to v2.vaultId, x.owner to v2.vaultId)
            for ((m, vaultId) in who) {
                val cut = todayCutOff(vaultId, m.userId)
                if (m in x.cutOff) assertEquals(x.cut[m.email], cut, "${m.email}: today's reading finds the exit the test stored")
                seen += Seen(m.userId, m.deviceId, m.email, vaultId, cut, answersOf(m.token, vaultId, m))
            }
            assertEquals(4, seen.count { it.cut != null }, "four members are cut off")
            s.db.close()
        }

        val dir = TestKit.tempDir("log-bound-older")
        val path = File(dir, "andvari.db").path
        olderDatabase(LogBoundSeam.beforeTheChange(Db.SCHEMA), File(current, "andvari.db").path, path)
        val lacking = rawDb(path) { c -> BaselineCatchUp.differences(c) }
        assertTrue(Db.headerSaysWriteAhead(File(path)), "the older database is in write-ahead mode, as a server leaves it")

        logBoundTest(TestKit.config(dir = dir), setUp = false) {
            val added = s.db.addedAtStart
            for (m in seen) {
                assertEquals(m.cut, storedCutOff(m.vaultId, m.userId), "${m.email} in ${m.vaultId}: the stored cut-off after the upgrade is today's reading")
            }
            for (m in seen) {
                val token = s.db.tx { c -> s.sessions.issue(c, m.userId, m.deviceId, "linux", passwordLogin = true).accessToken }
                assertEquals(m.answers, answersOf(token, m.vaultId, Me(m.email, userId = m.userId)), "${m.email} in ${m.vaultId}: the log fetch answers as before the upgrade")
            }
            // What the older database lacked is what the change added, and the start-up step added it.
            assertTrue(lacking.isNotEmpty(), "the older database lacks what the change added to store the cut-offs")
            assertTrue(added.isNotEmpty(), "the start-up step brought the older database up")
            s.db.close()
        }
        rawDb(path) { c -> assertEquals(emptyList(), BaselineCatchUp.differences(c), "after the start the database matches the baseline") }
        // A second start adds nothing more.
        Db(path, durable = false).use { db -> assertEquals(emptyList(), db.addedAtStart, "a second start adds nothing") }
    }
}
