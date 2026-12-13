package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.queryOne
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.cli.e2e.HybridGrantCliSeam as S

/**
 * The grants on the command-line tool, against the real server, through the tool's own
 * account session and its own host of the vault-log engine (the contact pins it reads from the account's record and its
 * own device anchor):
 *
 * - an addition stores a 0x02 grant within 3,551 characters, and the member's tool opens it;
 * - a grant row in the 0x01 form is `old_seal` on the tool;
 * - a contact whose record holds an ML-KEM key this device did not anchor is never sealed to; one whose record holds none
 *   is "link again", and nothing is sent.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantCliTest {
    private fun TestServer.storedGrant(vaultId: String, userId: String): String? =
        services.db.read { c -> c.queryOne("SELECT signedGrant FROM grants WHERE vaultId=? AND userId=?", vaultId, userId) { it.getString(1) } }

    private fun TestServer.logSize(vaultId: String): Long =
        services.db.read { c -> c.queryOne("SELECT COUNT(*) FROM vault_log WHERE vaultId=?", vaultId) { it.getLong(1) } } ?: 0L

    @Test
    fun theToolSealsGrantsAs02_andReadsA01GrantAsOldSeal() {
        TestServer().use { it.journey { val s = this
            Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.com")
            val ah = s.device("alice")
            Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.com", trustGate = true)
            val bh = s.device("bob")
            Steps.registerThrough(bh, s.origin, Steps.enrolLink(s), "bob@example.com", trustGate = true)
            connect(ah, bh, s.origin)
            val a = ah.account(s.origin)!!
            val b = bh.account(s.origin)!!

            // An addition: the stored grant is the hybrid seal, within the cap, and the member's tool opens it.
            a.synced()
            val v = a.ok(null, LogAction.Create("Family"))
            a.ok(v, LogAction.Add(b.userId, "writer"))
            val text = assertNotNull(s.storedGrant(v, b.userId), "the add stored its grant")
            assertTrue(text.length <= 3_551, "within the cap: ${text.length}")
            val blob = Bytes.fromB64(text)
            assertEquals(0x02, blob[0].toInt() and 0xff, "the hybrid seal's id")
            assertTrue(blob.size > 1 + 32 + 1_088 + 16, "the hybrid seal's overhead and a frame")
            accept(b, v)

            // The test plays the server: before the member reads it, the row of a second share carries a 0x01 grant.
            val v2 = a.ok(null, LogAction.Create("Second"))
            a.ok(v2, LogAction.Add(b.userId, "reader"))
            val old = byteArrayOf(1) + bh.crypto.sealTo(S.identityPub(b), bh.crypto.randomBytes(400))
            s.services.db.tx { c -> c.exec("UPDATE grants SET signedGrant=? WHERE vaultId=? AND userId=?", Bytes.toB64(old), v2, b.userId) }
            b.synced()
            val adoption = b.logs.adoption(v2)
            assertEquals("old_seal", S.adoptionCode(adoption), "a 0x01 grant row on the tool: $adoption")
        } }
    }

    @Test
    fun theToolNeverSealsToAnEkItDidNotAnchor_andAContactWithNoEkIsLinkAgain() {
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

            // The account's record of bob now names a valid ML-KEM key that is not the one this device compared.
            val v = a.ok(null, LogAction.Create("Family"))
            S.replaceContactEk(a, b.userId, AccountKem.fromIdentitySeed(ah.crypto, ByteArray(32) { 0x51 }).publicKey)
            val r = a.logs.append(v, LogAction.Add(b.userId, "writer"))
            if (r is AppendOutcome.Appended) {
                // Only if the device kept the key it compared (the record's change did not take): then the grant went to bob's
                // own keys, and bob's tool opens it.
                b.synced()
                assertIs<Adoption.AskAccept>(b.logs.adoption(v), "a grant the tool sent went to the key it anchored")
            } else {
                assertEquals(1L, s.logSize(v), "nothing was sent: the log holds the genesis only ($r)")
                assertNull(s.storedGrant(v, b.userId), "no grant row")
            }

            // A contact whose record holds no ML-KEM key, as one pinned before keys were bound: "link again", nothing sent.
            val v3 = a.ok(null, LogAction.Create("Third"))
            S.dropContactEk(a, b.userId)
            assertEquals(AppendOutcome.NotAllowed(S.LINK_AGAIN), a.logs.append(v3, LogAction.Add(b.userId, "writer")))
            assertEquals(1L, s.logSize(v3), "nothing was sent")
            assertNull(s.storedGrant(v3, b.userId), "no grant row")
        } }
    }
}
