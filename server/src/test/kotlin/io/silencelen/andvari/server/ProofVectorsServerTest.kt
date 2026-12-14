package io.silencelen.andvari.server

import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The signing sign-in, test 1: `spec/test-vectors/auth-proof.json` graded by the SERVER's own verifier (spec 03 §2.1,
 * strict libsodium verification only). Every `refuse` row (all 15, the three server-only strict rows among them) is refused; every `proofs` row
 * and the RFC 8032 anchor are accepted; the 0x0C `upgrade` rows and the `verifierForm` rows are read as the file says.
 * The test also builds M from each proofs row's parts by the spec's layout and requires the file's bytes, so the M the
 * other tests here build is the spec's M. And it prints, and pins, the version of the native libsodium the process
 * loaded, so a silent change of the native library shows.
 *
 * The file is read from the repository's `spec/test-vectors/` (or `ANDVARI_VECTORS_DIR`). It never skips: a missing
 * file is a failure.
 */
class ProofVectorsServerTest {
    private val v: JsonObject by lazy {
        val f = listOfNotNull(
            File("../spec/test-vectors/auth-proof.json"), File("spec/test-vectors/auth-proof.json"),
            System.getenv("ANDVARI_VECTORS_DIR")?.let { File(it, "auth-proof.json") },
        ).firstOrNull { it.isFile } ?: fail("spec/test-vectors/auth-proof.json is missing; these tests never skip")
        WireJson.json.parseToJsonElement(f.readText()).jsonObject
    }

    private fun JsonObject.s(k: String): String = this[k]?.jsonPrimitive?.content ?: fail("vector field $k is missing in $this")
    private fun JsonObject.bytes(k: String): ByteArray = SigninKit.unb64(s(k))
    private fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    private val keys: JsonObject get() = v["keys"]!!.jsonObject

    /** The public key a proofs row's `key` names. */
    private fun pubOf(key: String): ByteArray = when (key) {
        "chain" -> keys["chain"]!!.jsonObject.bytes("authSignPubB64")
        "kit" -> keys["kit"]!!.jsonObject.bytes("recoverySignPubB64")
        else -> keys["mk"]!!.jsonArray.map { it.jsonObject }.firstOrNull { it.s("name") == key }?.bytes("authSignPubB64")
            ?: fail("no key row named $key")
    }

    /** The server verifier's answer, which must be a plain true or false: a throw is a failure of its own. */
    private fun verdict(pub: ByteArray, m: ByteArray, sig: ByteArray, what: String): Boolean =
        runCatching { SigninTestSeam.verifyProof(pub, m, sig) }.getOrElse { fail("$what: the server verifier threw ${it::class.qualifiedName}: ${it.message}") }

    @Test
    fun theRfc8032Anchor_isAcceptedByTheServerVerifier() {
        val a = v["anchor"]!!.jsonObject
        assertTrue(verdict(hex(a.s("publicKeyHex")), hex(a.s("messageHex")), hex(a.s("signatureHex")), "anchor"), "RFC 8032 TEST 1")
    }

    @Test
    fun everyProofsRow_buildsTheFilesMessage_andIsAcceptedByTheServerVerifier() {
        val rows = v["proofs"]!!.jsonArray.map { it.jsonObject }
        assertEquals(7, rows.size, "the seven proofs rows of the spec")
        for (r in rows) {
            val name = r.s("name")
            val body = r.bytes("bodyB64")
            assertContentEquals(r.bytes("bodySha256B64"), SigninKit.sha256(body), "$name: body hash (no body is SHA-256 of nothing)")
            val m = SigninKit.message(r.s("purpose"), r.s("origin"), r.s("subject"), r.bytes("nonceB64"), SigninKit.sha256(body))
            assertContentEquals(r.bytes("messageB64"), m, "$name: M built from the spec's layout must be the file's M")
            assertTrue(verdict(pubOf(r.s("key")), m, r.bytes("signatureB64"), name), "$name: a good proof must be accepted")
        }
    }

    @Test
    fun everyRefuseRow_isRefusedByTheServerVerifier_withoutThrowing() {
        val rows = v["refuse"]!!.jsonObject["rows"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rows.size >= 15, "the spec's 15 refuse rows, got ${rows.size}")
        val serverOnly = rows.filter { it["graders"]?.jsonPrimitive?.content == "server" }.map { it.s("name") }.toSet()
        for (must in listOf("non-canonical S (S + L)", "small-order R (the neutral point)", "small-order public key (the neutral point)")) {
            assertTrue(must in serverOnly, "the strict row '$must' must be in the file as a server-graded row; server rows: $serverOnly")
        }
        val accepted = rows.filter { r ->
            assertEquals("refused", r.s("expect"), r.s("name"))
            verdict(r.bytes("publicKeyB64"), r.bytes("messageB64"), r.bytes("signatureB64"), r.s("name"))
        }.map { it.s("name") }
        assertEquals(emptyList(), accepted, "refuse rows the server verifier ACCEPTED (strict libsodium refuses every one)")
    }

    @Test
    fun theUpgradeRows_areReadByTheServersStatementCheck_asTheFileSays() {
        val u = v["upgrade"]!!.jsonObject
        val identityPub = keys["identity"]!!.jsonObject.s("identityPubB64")
        val newAuthPub = keys["mk"]!!.jsonArray.map { it.jsonObject }.first { it.s("name") == "mk-a" }.s("authSignPubB64")
        val ticket = v["proofs"]!!.jsonArray.map { it.jsonObject }.first { it.s("name") == u.s("proof") }.s("nonceB64")
        val origin = "https://vault.example.org"
        val rows = u["rows"]!!.jsonArray.map { it.jsonObject }
        assertTrue(rows.any { it.s("name") == "good" } && rows.size >= 7, "the good row and the six refused rows")
        for (r in rows) {
            val frame = r["statementFrameB64"]?.jsonPrimitive?.content ?: continue // no_statement: the route test covers it
            val got = runCatching {
                SigninTestSeam.upgradeStatementAccepted(SigninKit.unb64(frame), identityPub, u.s("userId"), origin, newAuthPub, ticket)
            }.getOrElse { fail("${r.s("name")}: the statement check threw ${it::class.qualifiedName}") }
            assertEquals(r.s("expect") == "accepted", got, "upgrade row ${r.s("name")}")
        }
        // The same good frame checked against another stored identity, or another ticket, is refused.
        val good = SigninKit.unb64(rows.first { it.s("name") == "good" }.s("statementFrameB64"))
        assertFalse(SigninTestSeam.upgradeStatementAccepted(good, SigninKit.b64(TestKit.Identity().curvePub), u.s("userId"), origin, newAuthPub, ticket), "another stored identityPub")
        assertFalse(SigninTestSeam.upgradeStatementAccepted(good, identityPub, u.s("userId"), origin, newAuthPub, SigninKit.b64(SigninKit.random(32))), "another ticket")
        assertFalse(SigninTestSeam.upgradeStatementAccepted(good, identityPub, u.s("userId"), "$origin/", newAuthPub, ticket), "a non-canonical origin")
        // The good frame with its purpose byte changed (0x0A, the veto) is refused, signature or not.
        val wrongCode = good.copyOf().also { it[4] = 0x0A }
        assertFalse(SigninTestSeam.upgradeStatementAccepted(wrongCode, identityPub, u.s("userId"), origin, newAuthPub, ticket), "purpose byte 0x0A")
    }

    @Test
    fun theVerifierFormRows_areReadAsTheFileSays() {
        for (r in v["verifierForm"]!!.jsonObject["rows"]!!.jsonArray.map { it.jsonObject }) {
            val got = runCatching { SigninTestSeam.verifierForm(r.s("verifier")) }.getOrElse { fail("${r.s("name")}: threw ${it::class.qualifiedName}") }
            assertEquals(r.s("expect"), got, "verifierForm row ${r.s("name")}")
        }
    }

    /** Spec 01 §3: the legacy pwhash verify meets a signing-form string and says false, never throws. */
    @Test
    fun theLegacyVerify_readsTheSigningFormAsNoMatch_withoutThrowing() {
        val pub = keys["chain"]!!.jsonObject.s("authSignPubB64")
        val authKey = keys["chain"]!!.jsonObject.s("authKeyB64")
        val stored = SigninSpec.VERIFIER_PREFIX + pub
        assertEquals(54, stored.length, "the signing form is 54 characters")
        val r = runCatching { ServerCrypto.verify(stored, authKey) }
        assertTrue(r.isSuccess, "ServerCrypto.verify threw on the signing form: ${r.exceptionOrNull()}")
        assertFalse(r.getOrThrow(), "a signing-form string must never match an authKey")
    }

    /** The loaded native library is printed, and pinned. */
    @Test
    fun theLoadedLibsodium_isPrinted_andIsThePinnedVersion() {
        // Load the server's verifier (and the legacy path) first, so the library they use is mapped.
        val a = v["anchor"]!!.jsonObject
        verdict(hex(a.s("publicKeyHex")), hex(a.s("messageHex")), hex(a.s("signatureHex")), "anchor")
        ServerCrypto.newToken()
        val found = SigninKit.loadedSodiumVersions()
        for ((where, version) in found) println("signing sign-in: libsodium sodium_version_string() = ${version ?: "(could not be asked)"}  [$where]")
        val read = found.filterValues { it != null }
        assertTrue(read.isNotEmpty(), "no loaded libsodium answered: $found")
        assertEquals(
            setOf(SigninSpec.PINNED_LIBSODIUM), read.values.toSet(),
            "the native libsodium changed (pinned ${SigninSpec.PINNED_LIBSODIUM}); a change of the verifying library needs a written security review: $read",
        )
    }
}
