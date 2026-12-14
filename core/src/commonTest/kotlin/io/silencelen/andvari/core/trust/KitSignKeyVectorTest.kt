package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.crypto.SignPublicKey
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The kit's sign key comes from the printed recovery secret under its own label, graded off `auth-proof.json`. */
class KitSignKeyVectorTest {
    private val crypto = createCryptoProvider()
    private val kit = vector("auth-proof.json").o("keys").o("kit")

    /** The vector's text in this code's base64 form, so the comparison is of bytes. */
    private fun text(key: String) = Bytes.toB64(kit.b64(key))

    @Test fun theKitSignKeyComesFromTheRecoverySecret() {
        val secret = kit.b64("recoverySecretB64")
        assertEquals(text("recoverySignSeedB64"), Bytes.toB64(MemberRecovery.signSeed(crypto, secret)), "seed")
        val kp = MemberRecovery.signKeypair(crypto, secret)
        assertEquals(text("recoverySignPubB64"), Bytes.toB64(kp.publicKey), "public key")
        assertTrue(SignPublicKey.accepts(crypto, kp.publicKey), "the kit key passes the shared key check")
        // The old kit proof is still derived alike from the same secret, and differs from the new seed.
        assertEquals(text("recoveryAuthKeyB64"), Bytes.toB64(MemberRecovery.authKey(crypto, secret)), "legacy recoveryAuthKey")
        assertFalse(MemberRecovery.signSeed(crypto, secret).contentEquals(MemberRecovery.authKey(crypto, secret)), "two labels, two keys")
    }
}
