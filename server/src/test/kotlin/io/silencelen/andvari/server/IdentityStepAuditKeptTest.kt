package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * The record of a stored identity step (`identity_step_stored`, spec 02's audit list) belongs to the account's security
 * record (spec 03 §13): it records a change to how the account's identity is checked. An account deleted after its step
 * was stored keeps that row under the deletion's pseudonym, as every retained row (`AccountDeletion.RETAINED_AUDIT_TYPES`),
 * for the 90 days the rows of a deleted account are kept; the janitor removes it with the account's other rows after that.
 */
class IdentityStepAuditKeptTest {

    @Test fun anAccountDeletedAfterItsStepKeepsTheStepsRowUnderThePseudonym_for90Days() = operatorStepTest {
        val op = operator()
        val bob = member("bob@example.com")
        val v2 = v2Genesis(op)
        storeGenesis(op, v2)
        assertEquals(OperatorStepSeam.STORED, post(op, honestStep(op, v2)).status.value, "the fixture: the step is stored")
        assertEquals(listOf(op.me.userId), stepRows(), "the fixture: one row records the stored step, under the account")
        // Card 1 hands the instance over to bob: op is a member now, and a member may delete its own account.
        val handover = putCard(op, 1, bob)
        assertEquals(200, handover.status.value, handover.bodyAsText())

        val gone = c.proved(
            HttpMethod.Post, "/api/v1/account/delete", """{"confirmEmail":"${op.me.email}","currentAuthKey":"${op.me.authKey}","leaves":[]}""", op.me.token,
        )
        assertEquals(200, gone.status.value, gone.bodyAsText())
        val pseudonym = assertNotNull(s.db.read { db -> db.queryOne("SELECT userId FROM audit WHERE type='account_delete'") { it.getString(1) } })
        assertNotEquals(op.me.userId, pseudonym, "the fixture: the deletion's pseudonym is a new id")
        assertEquals(listOf(pseudonym), stepRows(), "the step's row is kept, under the pseudonym")

        // Kept while the deletion is younger than 90 days; removed with the deleted account's other rows after that.
        clock.advance(AccountDeletion.AUDIT_RETENTION_MS - Clock.DAY_MS)
        Janitor(s).sweep()
        assertEquals(listOf(pseudonym), stepRows(), "still kept on day 89")
        clock.advance(2 * Clock.DAY_MS)
        Janitor(s).sweep()
        assertEquals(emptyList(), stepRows(), "gone after day 90, with the deleted account's other rows")
    }

    /** The account each `identity_step_stored` row is under, oldest first. */
    private fun OperatorStepWorld.stepRows(): List<String> =
        s.db.read { db -> db.queryAll("SELECT userId FROM audit WHERE type='identity_step_stored' ORDER BY id") { it.getString(1) } }
}
