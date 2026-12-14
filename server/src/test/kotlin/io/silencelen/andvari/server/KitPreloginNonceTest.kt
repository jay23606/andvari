package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Prelogin keeps a kit-recovery nonce only for an account whose kit can prove with it (spec 03 §2.1): a kit in the
 * signing form. A retired kit, an old-form kit and no kit at all get a nonce of the same shape that is never kept.
 */
class KitPreloginNonceTest {
    private suspend fun kitNonce(c: io.ktor.client.HttpClient, s: Services, email: String): ByteArray {
        s.limiter.clear()
        val r = SigninKit.prelogin(c, email, PreloginPurpose.RECOVERY_VERIFY)
        val text = r.bodyAsText()
        assertEquals(200, r.status.value, text)
        return SigninKit.unb64(WireJson.json.parseToJsonElement(text).jsonObject["nonce"]!!.jsonPrimitive.content)
    }

    @Test
    fun aRetiredKit_getsNoKeptNonce_onlyASigningFormKitDoes() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val retired = SigninKit.seedSigning(s, "retired-kit-nonce@example.org")
        SigninKit.legacyKit(s, retired.userId)
        s.db.tx { it.exec("UPDATE member_recovery SET recoveryVerifier=? WHERE userId=?", VerifierForm.RETIRED, retired.userId) }
        val old = SigninKit.seedSigning(s, "old-kit-nonce@example.org")
        SigninKit.legacyKit(s, old.userId)
        val none = SigninKit.seedSigning(s, "no-kit-nonce@example.org")
        val signing = SigninKit.seedSigning(s, "signing-kit-nonce@example.org")
        SigninKit.signingKit(s, signing.userId)

        assertNull(s.proofNonces.take(kitNonce(c, s, retired.email)), "a retired kit cannot prove: no nonce is kept")
        assertNull(s.proofNonces.take(kitNonce(c, s, old.email)), "an old-form kit proves without a nonce: none is kept")
        assertNull(s.proofNonces.take(kitNonce(c, s, none.email)), "no kit: none is kept")
        assertNotNull(s.proofNonces.take(kitNonce(c, s, signing.email)), "a signing-form kit gets its nonce kept")
    }
}
