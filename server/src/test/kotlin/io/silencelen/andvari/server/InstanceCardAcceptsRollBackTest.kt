package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The incoming operator's acceptance of a handover is kept in a table of its own, `instance_card_accepts`, never in a new
 * column of a table the build before knows, so that the build before starts on a database this build has run on: a
 * roll-back of the server stays possible (spec 02 section 5.1).
 *
 * **The build before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the table: the
 * two were compared statement by statement with that build's `Db.kt` when this test was written, and they differ by that
 * one statement alone (the first test holds the derived schema to that). Its start-up step is
 * [BaselineCatchUp.differences] against that schema, the same code this build runs, which did not change with the table:
 * it takes a database as it is exactly when that list is empty, and does not look at tables it does not name. What it
 * writes is done here in SQL, statement for statement as its code runs the statements that touch the cards and the roles,
 * none of it touching the new table. That the check is the one both builds shipped is held by [RollBackCheckSourceTest].
 */
class InstanceCardAcceptsRollBackTest {
    private val buildBefore: List<String> = Db.SCHEMA.filterNot { "instance_card_accepts" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** One start of this build on the database in [dir]. */
    private fun thisBuild(dir: File, clock: MutableClock, body: suspend OperatorAcceptWorld.() -> Unit) = testApplication {
        val s = TestKit.services(TestKit.config(dir = dir), clock = clock)
        application { andvariModule(s) }
        OperatorAcceptWorld(s, clock, client).body()
        s.db.close()
    }

    private fun accepts(c: Connection): Long = c.count("SELECT COUNT(*) FROM instance_card_accepts")

    /** Acceptances whose card is no longer stored. */
    private fun orphans(c: Connection): Long = c.count("SELECT COUNT(*) FROM instance_card_accepts WHERE seq NOT IN (SELECT seq FROM instance_cards)")

    @Test
    fun theBuildBefore_isThisSchemaWithoutTheTable() {
        val dropped = Db.SCHEMA.filter { it !in buildBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(listOf("CREATE TABLE instance_card_accepts"), dropped)
    }

    /**
     * A database this build ran on, with a stored handover and its acceptance: the build before takes it as it is. It then
     * stores a handover card with no acceptance and resets the instance identity, which drops the cards and leaves the
     * acceptance behind; it still takes the database. When this build starts again, its own start-up step finds nothing
     * to add and no acceptance is left without its card, and the build before takes the database again.
     */
    @Test
    fun aDatabaseThisBuildRanOnWithAHandover_isTakenByTheBuildBefore_andNoAcceptanceOutlivesItsCardWhenThisBuildReturns() {
        val clock = MutableClock(1_800_000_000_000L)
        val dir = TestKit.tempDir()
        val path = File(dir, "andvari.db").path
        var cardBack = ""
        var name = ""
        var opId = ""
        thisBuild(dir, clock) {
            val op = account("op@example.com", role = "operator")
            val bob = account("bob@example.com")
            val opToken = token(op)
            card0(op, opToken)
            val r = put(op, opToken, nextCard(op, bob), honestAccept(bob))
            assertEquals(200, r.status.value, "the handover with its acceptance")
            // Bob's handover card back to op, signed now; the build before stores it later, with no acceptance.
            cardBack = nextCard(bob, op)
            name = setupName
            opId = op.userId
        }

        raw(path).use { c ->
            assertEquals(1L, accepts(c), "this build kept the handover's acceptance")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes a database this build ran on")
            val now = clock.now()
            // As the build before stores a handover: the role switch and the card, and no acceptance,
            c.exec("UPDATE users SET role='member' WHERE role='operator'")
            c.exec("UPDATE users SET role=? WHERE userId=?", "operator", opId)
            c.exec(
                "INSERT INTO instance_cards(seq,hash,frame,operatorId,name,recoveryFp,storedAt) VALUES(?,?,?,?,?,?,?)",
                2L, sha256Hex(Bytes.fromB64(cardBack)), cardBack, opId, name, "none", now,
            )
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database after its handover")
            // and as it resets the instance identity: the role, the cards and the rotations, then a new setup link.
            c.exec("UPDATE users SET role='member' WHERE role='operator'")
            c.exec("DELETE FROM instance_cards")
            c.exec("DELETE FROM recovery_rotations")
            val setup = c.queryOne("SELECT instanceId,name FROM instance_setup WHERE id=1") { InstanceSetupRow(it.getString(1), it.getString(2)) }!!
            HostLinks.mintSetup(c, TestKit.config(dir = dir), setup, now)
            assertEquals(1L, orphans(c), "the build before's reset leaves the acceptance behind")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before still takes the database after its reset")
        }

        thisBuild(dir, clock) {
            assertEquals(emptyList(), s.db.read { db -> BaselineCatchUp.differences(db) }, "this build finds its own layout")
            s.db.read { db -> assertEquals(0L, orphans(db), "no acceptance outlives its card") }
            s.db.read { db -> assertEquals(0L, accepts(db)) }
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database again")
            assertEquals(0L, accepts(c))
        }
    }
}
