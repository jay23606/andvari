package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.client.onboard.RecoveryChoiceKind
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.client.state.RecoveryRecord
import io.silencelen.andvari.hostile.proxy.Resp
import io.silencelen.andvari.hostile.proxy.answer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The served recovery key with only ONE part replaced (spec 04 §5, spec 03 §17.4): `GET /recovery-pubkey` serves the
 * pinned card's X25519 key beside an ML-KEM-768 key the server chose (and, the other way round, the pinned ML-KEM key
 * beside a server X25519 key). The fingerprint is over BOTH keys, so neither half-swapped pair hashes to the pinned
 * `recoveryFp`: it is not an offer, opting in is refused, and nothing is sealed to it. A copy sealed to a pinned X25519 key
 * and a server ML-KEM key would be guarded by X25519 alone.
 */
class RecoveryKeyHalfSwapLiesTest {
    private val crypto = createCryptoProvider()
    private val password get() = Steps.PASSWORD.toCharArray()

    /** The instance recovery key the pinned card names. */
    private val recoveryKey = TestRecoveryKey.random(crypto)

    /** A recovery key of the server's own: only one of its parts is served at a time. */
    private val serverKey = TestRecoveryKey.random(crypto)

    private fun World.serve(text: String) =
        proxy.on(WireRoute.RECOVERY_PUBKEY, handler = answer { Resp(200, mapOf("Content-Type" to "text/plain"), text.encodeToByteArray()) })

    @Test fun thePinnedX25519KeyBesideAServerChosenMlKemKeyIsNeverOfferedAndNothingIsSealed() = world(extraSetup = recoveryKey.setup) {
        operator()
        val ah = member("alice")
        val pinnedX25519ServerKem = Bytes.toB64(recoveryKey.pub) + "." + Bytes.toB64(serverKey.ek)
        val serverX25519PinnedKem = Bytes.toB64(serverKey.pub) + "." + Bytes.toB64(recoveryKey.ek)
        // The precondition the refusal rests on: each half-swapped pair has another fingerprint than the pinned one.
        assertNotEquals(recoveryKey.fp, Escrow.recoveryFingerprint(crypto, recoveryKey.pub, serverKey.ek))
        assertNotEquals(recoveryKey.fp, Escrow.recoveryFingerprint(crypto, serverKey.pub, recoveryKey.ek))

        for ((what, text) in listOf("pinned X25519, server ML-KEM" to pinnedX25519ServerKem, "server X25519, pinned ML-KEM" to serverX25519PinnedKem)) {
            val swap = serve(text)
            val mark = proxy.mark()
            val settings = ah.recoverySettings(ah.session(origin)!!)
            assertNull(settings.operatorOffer(), "$what: a pair whose fingerprint over both keys is not the pinned one is not an offer")
            assertEquals(
                Reauthed.Refused("operator_recovery_unavailable"),
                settings.setPosture(RecoveryChoiceKind.OPERATOR, null, understood = true, password = password),
                what,
            )
            assertTrue(sent(ah, WireRoute.ACCOUNT_RECOVERY_PUT, mark).isEmpty() && sent(ah, WireRoute.ESCROW_SELF, mark).isEmpty(), "$what: nothing was sealed")
            assertTrue(sent(ah, WireRoute.RECOVERY_PUBKEY, mark).isNotEmpty(), "$what: the served key was read, and refused")
            swap.remove()
        }

        // Control: the genuine pair is the offer, and the copy names the pinned fingerprint.
        val settings = ah.recoverySettings(ah.session(origin)!!)
        val offer = assertNotNull(settings.operatorOffer(), "the genuine pair is offered")
        val on = assertIs<Reauthed.Done<RecoveryRecord>>(settings.setPosture(RecoveryChoiceKind.OPERATOR, offer, understood = true, password = password))
        assertEquals(recoveryKey.fp, on.value.fp)
    }
}
