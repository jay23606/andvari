package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.queryOne
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import io.silencelen.andvari.cli.e2e.HybridGrantCliSeam as S

/**
 * "Link again" on the command-line tool, through its own account session and its own host of the vault-log engine,
 * against the real server: once the account's record of a contact names an ML-KEM key this device did not anchor, the
 * tool's book makes the contact "link again", and an addition is refused as exactly that, with nothing sent. A share
 * made before the change is left as it was. Control first: the same contact, before the change, gets a 0x02 grant.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantCliLinkAgainTest {
    private fun TestServer.storedGrant(vaultId: String, userId: String): String? =
        services.db.read { c -> c.queryOne("SELECT signedGrant FROM grants WHERE vaultId=? AND userId=?", vaultId, userId) { it.getString(1) } }

    private fun TestServer.logSize(vaultId: String): Long =
        services.db.read { c -> c.queryOne("SELECT COUNT(*) FROM vault_log WHERE vaultId=?", vaultId) { it.getLong(1) } } ?: 0L

    @Test
    fun aRecordNamingAKeyThisDeviceDidNotAnchor_isLinkAgainOnTheTool_andNothingIsSent() {
        TestServer().use { it.journey { val s = this
            Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.com")
            val ah = s.device("alice")
            Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.com", trustGate = true)
            val bh = s.device("bob")
            Steps.registerThrough(bh, s.origin, Steps.enrolLink(s), "bob@example.com", trustGate = true)
            connect(ah, bh, s.origin)
            val a = ah.account(s.origin)!!
            val b = bh.account(s.origin)!!
            a.synced()

            // Control: before the change the contact is current here and gets a 0x02 grant.
            val v1 = a.ok(null, LogAction.Create("Family"))
            a.ok(v1, LogAction.Add(b.userId, "writer"))
            val first = Bytes.fromB64(assertNotNull(s.storedGrant(v1, b.userId), "the control add stored its grant"))
            assertEquals(0x02, first[0].toInt() and 0xff, "the hybrid seal")

            // The record now names another valid ML-KEM key; this device's anchor still covers bob's own.
            val v2 = a.ok(null, LogAction.Create("Second"))
            S.replaceContactEk(a, b.userId, AccountKem.fromIdentitySeed(ah.crypto, ByteArray(32) { 0x52 }).publicKey)
            val r = a.logs.append(v2, LogAction.Add(b.userId, "writer"))
            assertEquals(AppendOutcome.NotAllowed(S.LINK_AGAIN), r, "a key this device did not anchor: link again")
            assertEquals(1L, s.logSize(v2), "nothing was sent: the log holds the genesis only")
            assertNull(s.storedGrant(v2, b.userId), "no grant row")

            // The share made before the change stays as it was.
            assertIs<String>(s.storedGrant(v1, b.userId), "the first share's grant row is untouched")
        } }
    }
}
