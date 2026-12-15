package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.client.account.Fetched
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.client.recovery.AssistedStep
import io.silencelen.andvari.core.client.recovery.WireAssistedRecovery
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.RecoveryKeys
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AdminRecoveryRequest
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.AnswerRead
import io.silencelen.andvari.core.trust.AnswerToken
import io.silencelen.andvari.core.trust.AssistedRecovery
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import io.silencelen.andvari.hostile.proxy.editRequest
import io.silencelen.andvari.hostile.proxy.set
import io.silencelen.andvari.hostile.proxy.str
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A proxy that swaps ONLY the device's ML-KEM request key (`rKem`) on its way to the server (spec 04 §7 step 1 and
 * step 3 item 2; spec 03 §18.1). The device's `rPub` reaches the server untouched, so the operator console lists the
 * request as `<rPub>.<rKem'>` with a key the device does not hold.
 *
 * The refusal the spec gives: the request code covers BOTH keys, so the code the device shows (over its own `rKem`) does
 * not match the listed key, and `recovery-cli assist` stops with `request_code_mismatch` before it reads the identity
 * file or asks for the seed ("this stops a server that swapped `rPub` or `rKem`"). Pinned here through the shared check
 * that `assist` runs ([AssistedRecovery.requestCodeMatches]); the harness does not run the offline tool.
 *
 * Second wall: an answer sealed to the listed pair anyway (an operator who skipped the code) is fulfilled by the server
 * but never opens on the device: its pick-up stops as `unopenable`, the request is kept.
 */
class RequestKemSwapLiesTest {
    private val crypto = createCryptoProvider()
    private val recoveryKey = TestRecoveryKey.random(crypto)

    /** An ML-KEM-768 key the server chose (it passes the FIPS 203 checks, so the server takes it). */
    private val serverKem: ByteArray = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32)).publicKey

    private suspend fun World.asking(tag: String): Pair<Host, AssistedStep.Waiting> {
        val d = device(tag)
        val target = assertIs<AssistedStep.ConfirmTarget>(d.assisted.start("alice@example.org", origin))
        val seen = Steps.mailCount(server, "alice@example.org", "recovery_request_code")
        val requested = assertIs<AssistedStep.Requested>(d.assisted.request(target))
        val code = Steps.awaitCode(server, "alice@example.org", "recovery_request_code", seen)
        return d to assertIs<AssistedStep.Waiting>(d.assisted.verifyCode(requested, code))
    }

    private fun answerFor(row: AdminRecoveryRequest, instanceId: String, uvk: ByteArray): AnswerRead.Ok {
        val commit = crypto.randomBytes(32)
        val fields = AssistedRecoveryFields(instanceId, row.userId, row.requestId, row.rPub, uvk, 1_800_000_000_000L, email = row.email, commit = commit)
        val sealed = AssistedRecovery.seal(crypto, Bytes.fromB64(row.rPub), Bytes.fromB64(assertNotNull(row.rKem)), AssistedRecovery.sign(crypto, crypto.signKeypairFromSeed(recoveryKey.seed), fields))
        val token = AnswerToken.format(row.requestId, row.rPub, AssistedRecovery.commitHash(crypto, commit), sealed)
        return assertIs<AnswerRead.Ok>(AnswerToken.read(token, row.requestId, row.rPub, row.email))
    }

    @Test fun aSwappedRequestKemIsCaughtByTheCodeOverBothKeys_andAnAnswerSealedToItNeverOpens() = world(extraSetup = recoveryKey.setup) {
        val oh = operator()
        val ah = member("alice")
        val settings = ah.recoverySettings(ah.session(origin)!!)
        assertIs<Reauthed.Done<*>>(settings.setPosture(RecoveryChoiceKind.OPERATOR, settings.offerOnceItComes(), true, Steps.PASSWORD.toCharArray()))
        val uvk = ah.session(origin)!!.session.account.uvk.copyOut()
        val instanceId = oh.trust.pinFor(origin)!!.instanceId

        var deviceKem: String? = null
        var deviceRPub: String? = null
        proxy.on(WireRoute.RECOVERY_REQUEST_CREATE, "d", handler = editRequest {
            deviceKem = it.str("rKem")
            deviceRPub = it.str("rPub")
            it.set("rKem", Bytes.toB64(serverKem))
        })
        val (d, waiting) = asking("d")
        val ownKem = Bytes.fromB64(assertNotNull(deviceKem, "the device sent an rKem"))
        server.advance(7 * 86_400_000L + 60_000)

        val op = oh.operator(oh.session(origin)!!)
        val requestId = proxy.last(WireRoute.RECOVERY_REQUEST_CREATE, "d")!!.upstream!!.json!!.str("requestId")!!
        val row = assertIs<Fetched.Ok<List<AdminRecoveryRequest>>>(op.recoveryRequests()).value.single { it.requestId == requestId }
        assertEquals(deviceRPub, row.rPub, "rPub reached the server untouched")
        assertEquals(Bytes.toB64(serverKem), row.rKem, "the listed rKem is the swapped one")
        assertNotEquals(deviceKem, row.rKem)

        // The refusal: the code the device shows is over its OWN two keys, so against the listed key it does not match
        // (request_code_mismatch, before the identity file or the seed); against the device's own key it does.
        val listedRPub = Bytes.fromB64(row.rPub)
        assertFalse(AssistedRecovery.requestCodeMatches(crypto, waiting.requestCode, listedRPub, serverKem), "request_code_mismatch: assist stops here")
        assertTrue(AssistedRecovery.requestCodeMatches(crypto, waiting.requestCode, listedRPub, ownKem), "control: the code matches the keys the device made")

        // Second wall: an answer sealed to the listed pair anyway is taken by the server and never opens on the device.
        assertIs<Reauthed.Done<Unit>>(op.fulfil(requestId, answerFor(row, instanceId, uvk), Steps.PASSWORD.toCharArray()))
        assertEquals(AssistedStep.Stopped(WireAssistedRecovery.UNOPENABLE), d.assisted.poll(waiting), "sealed to a key the device does not hold")
        assertEquals(listOf(origin), d.assisted.keptOrigins(), "the request is kept")
    }
}
