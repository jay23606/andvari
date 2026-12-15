package io.silencelen.andvari.core.client.devicelink

import io.silencelen.andvari.core.client.net.ProvedCalls
import io.silencelen.andvari.core.crypto.AuthProof
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.ChallengeRequest
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The existing device's approval (row 65) goes out as every other † request does: through `ProvedCalls.reauth`, a
 * row-94 nonce for `reauth|POST|/api/v1/device-links/<linkId>/approve` and then the approval with a proof by the
 * account's sign-in key over the exact body, the account's userId as subject, for the origin the session talks to.
 * When the server refuses the proof, nothing reads as approved on either device, nothing is kept on the approving
 * device, and the approval is not sent again by itself.
 */
class ApproveSendsProofTest {
    private val pw get() = ApproveProofRig.PASSWORD.toCharArray()

    @Test fun theApproval_carriesAFreshProofForItsOwnLink_signedForThisOrigin() = runBlocking<Unit> {
        val rig = ApproveProofRig().setUp()
        val step = rig.approvable()
        val linkId = rig.linkId
        val from = rig.sent.size
        val next = LinkApproveClientSeam.approve(rig.e, step, rig.reauth(), pw)
        val after = rig.sent.drop(from)
        val approvals = after.filter { it.route == WireRoute.DEVICE_LINK_APPROVE }
        assertEquals(1, approvals.size, "one approval: ${after.map { it.route }}")
        val approval = approvals.single()
        val proof = assertNotNull(approval.proof, "the approval carries an X-Andvari-Proof")
        assertEquals(linkId, approval.pathParams["linkId"])
        val purpose = AuthProof.reauthPurpose("POST", ProvedCalls.path(WireRoute.DEVICE_LINK_APPROVE, mapOf("linkId" to linkId)))
        assertEquals("reauth|POST|/api/v1/device-links/$linkId/approve", purpose)
        // Its nonce was asked for this very purpose, on this session, at this origin, before the approval.
        val challenges = after.filter { it.route == WireRoute.ACCOUNT_CHALLENGE }
        assertEquals(1, challenges.size, "one nonce asked: ${after.map { it.route }}")
        assertEquals(purpose, WireJson.json.decodeFromString(ChallengeRequest.serializer(), challenges.single().body!!).purpose)
        assertTrue(after.indexOf(challenges.single()) < after.indexOf(approval), "the nonce comes first")
        assertTrue(after.all { it.origin == rig.instance.origin }, "everything went to the session's origin: ${after.map { it.origin }}")
        // The instance found it signed by this account's key, over that purpose, this origin and the exact body bytes.
        assertEquals(listOf<String?>(rig.userId), rig.verdicts, "the proof verifies as this account's")
        rig.instance.proofs.assertNoAuthKeyField(approval.body)
        // And by its own reading: the header is <nonce>.<signature>, and the signature names this origin and no other.
        val parts = proof.split('.')
        assertEquals(2, parts.size, proof)
        assertEquals(43, parts[0].length, "a 32-byte nonce: $proof"); assertEquals(86, parts[1].length, "a 64-byte signature: $proof")
        val nonce = Bytes.fromB64Canonical(parts[0])!!
        val sig = Bytes.fromB64Canonical(parts[1])!!
        val bytes = approval.body?.encodeToByteArray() ?: ByteArray(0)
        fun verifies(origin: String, subject: String = rig.userId, p: String = purpose) =
            rig.crypto.signVerifyDetached(rig.signKeys.publicKey, sig, AuthProof.message(rig.crypto, p, origin, subject, nonce, bytes))
        assertTrue(verifies(rig.instance.origin), "signed for the session's origin")
        assertFalse(verifies("https://other.example"), "not for another origin")
        assertFalse(verifies(rig.instance.origin, subject = ApproveProofRig.EMAIL), "the subject is the userId, not the address")
        assertFalse(verifies(rig.instance.origin, p = AuthProof.pickupPurpose(linkId)), "not the pickup's purpose")
        // Approved, on the server and on the new device.
        assertIs<ExistingStep.Approved>(next)
        assertEquals("approved", rig.server.rows[linkId]?.state)
        assertIs<NewStep.PasswordNeeded>(rig.newDeviceLooks(), "the new device now asks for the password")
    }

    @Test fun aRefusedProof_showsNothingApproved_keepsNothing_andIsNotSentAgain() = runBlocking<Unit> {
        for (code in listOf("reauth_failed", "reauth_required")) {
            val rig = ApproveProofRig().setUp()
            rig.refuseApproval = code
            val step = rig.approvable()
            val linkId = rig.linkId
            val kept = rig.eKept()
            val from = rig.sent.size
            val next = LinkApproveClientSeam.approve(rig.e, step, rig.reauth(), pw)
            val after = rig.sent.drop(from)
            val approvals = after.filter { it.route == WireRoute.DEVICE_LINK_APPROVE }
            assertEquals(1, approvals.size, "$code: the approval is sent once, never again by itself: ${after.map { it.route }}")
            assertNotNull(approvals.single().proof, "$code: the approval that was refused carried a proof")
            assertFalse(next is ExistingStep.Approved, "$code: the approving device does not show it approved: $next")
            // Not the same step back: that answer means "the server asked this device to wait, approve again", and the
            // command-line tool's loop then sends the approval again every two seconds, each one a counted wrong proof.
            assertIs<ExistingStep.Stopped>(next, "$code: the approval ends, said as a stop: $next")
            assertNull(rig.server.rows[linkId]?.approve, "$code: the link server never took an approval")
            assertFalse(rig.server.rows[linkId]?.state == "approved", "$code: not approved on the server")
            assertFalse(rig.newDeviceLooks() is NewStep.PasswordNeeded, "$code: the new device is not told to go on")
            assertEquals(kept, rig.eKept(), "$code: the approving device keeps nothing new")
        }
    }
}
