package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KeyPairBytes
import java.io.File

/*
 * THE RECOVERY COPIES' TEST SEAM (server): the ONE file of the server's tests that names an API of the recovery copies
 * sealed with the hybrid seal before it exists (spec 01 section 6.9 items 4 to 6; spec 03 sections 3.1, 3.2, 14.3, 17.4,
 * 18.1 and 18.6; spec 04 section 1).
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of
 * a placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must
 * MEAN; a real API that cannot keep that meaning is a question for a written security review, not an edit. Entries
 * marked EXISTS TODAY name an API that exists at the commit these tests were written against (aligned to the signing
 * sign-in); they are here only so that a later change to them is aligned in this one file.
 *
 * Nothing here may check a copy, a key or a fingerprint: those checks are what the tests test.
 */
object RecoveryCopyServerSeam {

    /**
     * PLACEHOLDER (configured keys): a test server configured with operator recovery under the X25519 key [pub] and the
     * ML-KEM key [ek], the fingerprint over both set as the configuration's own (as `andvari setup` writes it).
     */
    fun config(pub: ByteArray, ek: ByteArray, dir: File = TestKit.tempDir()): Config = TestKit.config(dir = dir, recoveryKey = pub, recoveryKem = ek)

    /**
     * PLACEHOLDER (fingerprint): the shared recovery fingerprint over both keys, the one the server's start-up check uses.
     * The tests compare it with the specification's construction, computed in the test.
     */
    fun recoveryFp(pub: ByteArray, ek: ByteArray): String = Escrow.recoveryFingerprint(TestKit.crypto, pub, ek)

    /** EXISTS TODAY: the server read from an environment, as at start; a refused start throws [ConfigError]. */
    fun fromEnv(env: Map<String, String>): Config = Config.fromEnv({ env[it] }, { })

    /** EXISTS TODAY (aligned to the signing sign-in): a request to a re-authenticated route whose [body] names `currentAuthKey`. */
    suspend fun reauthed(c: HttpClient, method: HttpMethod, path: String, body: String, token: String): HttpResponse =
        c.proved(method, path, body, token)

    /** EXISTS TODAY (aligned to the signing sign-in): the body of `PUT /recovery/self-setup` storing [wrappedB64] as the kit's copy. */
    fun kitSetupBody(me: Me, wrappedB64: String, kitText: String): String =
        ProofKit.withPubs("""{"currentAuthKey":"${me.authKey}","memberRecovery":{"recoveryWrappedUvk":"$wrappedB64","recoveryAuthKey":"$kitText"}}""")

    /** EXISTS TODAY: a fresh access token on [me]'s current device (the clock moved past the access lifetime). */
    fun fresh(s: Services, me: Me): String = s.db.tx { c -> s.sessions.issue(c, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }

    /** EXISTS TODAY: a signed frame of [purposeCode] over [statement] by [signer] (the same framing `TestKit.Identity.frame` uses). */
    fun frame(identity: TestKit.Identity, purposeCode: Int, statement: String): ByteArray = identity.frame(purposeCode, statement)

    /** EXISTS TODAY: the test identity's signing pair. */
    fun signerOf(identity: TestKit.Identity): KeyPairBytes = identity.sign
}
