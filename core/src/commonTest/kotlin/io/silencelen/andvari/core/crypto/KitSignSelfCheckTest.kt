package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The kit's public sign key is handed out for sending only after its own key signed and verified the local probe. */
class KitSignSelfCheckTest {
    private val crypto = createCryptoProvider()

    /** An engine whose signature check fails for the self-check probe alone (every other check as the real one). */
    private val failsTheProbe = object : CryptoProvider by crypto {
        override fun signVerifyDetached(publicKey: ByteArray, signature: ByteArray, message: ByteArray): Boolean =
            if (message.decodeToString() == "andvari/v2|auth-sign self-check") false else crypto.signVerifyDetached(publicKey, signature, message)
    }

    @Test fun aKitKeyThatVerifiesItsOwnSignatureIsTheSamePublicKeyAsBefore() {
        val secret = ByteArray(32) { it.toByte() }
        assertEquals(MemberRecovery.signPubB64(crypto, secret), MemberRecovery.checkedSignPubB64(crypto, secret))
    }

    @Test fun aKitKeyThatFailsTheSelfCheckIsNeverHandedOut() {
        val secret = ByteArray(32) { it.toByte() }
        assertNull(MemberRecovery.checkedSignPubB64(failsTheProbe, secret))
    }
}
