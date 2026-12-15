package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.model.wire.EscrowUpload
import io.silencelen.andvari.core.model.wire.RecoveryRequestCreated
import io.silencelen.andvari.core.model.wire.WireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The server's side of the recovery copies under the hybrid seal (spec 01 section 6.9 items 4 to 6; spec 03 sections
 * 3.1, 3.2, 14.3, 17.4, 18.1 and 18.6; spec 04 sections 1 and 3). The server cannot open a copy and never sees a
 * plaintext key: it stores the sealed copy byte for byte, refuses every copy that is not exactly 1,544 + E bytes (so no
 * copy of the form before the hybrid seal can be stored, or put back over a new one), leaves the stored copy untouched by
 * any refused write, serves both recovery keys in their text form, refuses to start on a fingerprint that does not
 * cover both keys, takes an answer only at exactly 1,613 + E bytes and a request only with its ML-KEM key, and keeps
 * exactly one kit copy per account, replaced in one step.
 *
 * Every wrong input is a harmless value of the wrong size or form; nothing in the product is changed.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopyServerTest {
    private val seam = RecoveryCopyServerSeam
    private val crypto = TestKit.crypto
    private val recovery = TestKit.Identity()
    private val pub = recovery.curvePub
    private val ek = MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)).publicKey
    private val fp = specFp(pub, ek)

    private val addresses = listOf("a@example.com", "ann@example.com", "x".repeat(64) + "@example.com")

    /** spec 04 section 1, computed here: SHA-256("andvari/v2|recovery-f3" || 0x00 || pub || SHA-256(ek) || 00 00 00), hex. */
    private fun specFp(p: ByteArray, e: ByteArray): String =
        sha256Hex("andvari/v2|recovery-f3".encodeToByteArray() + byteArrayOf(0) + p + crypto.sha256(e) + byteArrayOf(0, 0, 0))

    private fun e(address: String) = (4 * address.encodeToByteArray().size + 2) / 3
    private fun copyBytes(address: String) = 1_544 + e(address)
    private fun answerBytes(address: String) = 1_613 + e(address)
    private fun filler(bytes: Int, f: String = fp, fill: Byte = 7, id: Byte = 2) = EscrowUpload(Bytes.toB64(ByteArray(bytes) { if (it == 0) id else fill }), f)

    /** The sizes that are not the one size: the form before the hybrid seal, the old version-2 copy, one byte either side. */
    private fun wrongSizes(address: String, f: String = fp) = listOf(
        "the copy of the form before the hybrid seal" to filler(456 + e(address), f, id = 1),
        "the old version-2 copy" to filler(445, f, id = 1),
        "one byte short" to filler(copyBytes(address) - 1, f),
        "one byte over" to filler(copyBytes(address) + 1, f),
    )

    private fun storedCopy(s: Services, userId: String): Triple<String, String, Long>? =
        s.db.read { it.queryOne("SELECT sealed,fingerprint,updatedAt FROM escrow WHERE userId=?", userId) { r -> Triple(r.getString(1), r.getString(2), r.getLong(3)) } }

    private suspend fun HttpClient.registerWith(s: Services, me: Me, escrow: EscrowUpload) =
        s.limiter.clear().let { call(HttpMethod.Post, "/api/v1/auth/register", me.register(s, Flow.enrolAuth(s), "operator", escrow)) }

    @Test
    fun theConfiguredFingerprintIsTheOneOverBothKeys() {
        assertEquals(fp, seam.recoveryFp(pub, ek), "the shared function is the specification's construction")
        assertNotEquals(sha256Hex(pub), fp, "never the form over the X25519 key alone")
        assertEquals(fp, seam.config(pub, ek).recoveryFpOrNone)
    }

    @Test
    fun registrationStoresOnlyACopyOfExactly1544PlusEBytesAndStoresItByteForByte() = testApplication {
        val s = TestKit.services(seam.config(pub, ek))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        for (address in addresses) {
            val me = Me(address)
            for ((what, bad) in wrongSizes(address)) {
                val r = c.registerWith(s, me, bad)
                assertEquals(400, r.status.value, "$address, $what: ${r.bodyAsText()}")
                assertEquals("escrow_wrong_form", r.errorCode(), "$address, $what")
            }
            assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM users WHERE userId=?", me.userId) }, "$address: no account")
            val good = filler(copyBytes(address), fill = 3)
            assertEquals(200, c.registerWith(s, me, good).status.value, address)
            val stored = storedCopy(s, me.userId)!!
            assertEquals(good.sealed to fp, stored.first to stored.second, "$address: stored byte for byte")
        }
    }

    @Test
    fun turningOperatorRecoveryOnStoresOnlyTheOneSizeAndARefusedCopyNeverReplacesTheStoredOne() = testApplication {
        val s = TestKit.services(seam.config(pub, ek))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        for (address in addresses) {
            val me = Flow.member(c, s, address)
            suspend fun put(e: EscrowUpload, base: Long) = s.limiter.clear().let {
                seam.reauthed(
                    c, HttpMethod.Put, "/api/v1/account/recovery",
                    """{"posture":"operator","escrow":{"sealed":"${e.sealed}","fingerprint":"${e.fingerprint}"},"currentAuthKey":"${me.authKey}","accountState":{"sealedState":"AAAA","baseSeq":$base}}""",
                    me.token,
                )
            }
            for ((what, bad) in wrongSizes(address)) assertEquals("escrow_wrong_form", put(bad, 0).errorCode(), "$address, $what")
            assertEquals(null, storedCopy(s, me.userId), "$address: nothing stored")
            val first = filler(copyBytes(address), fill = 4)
            assertEquals(200, put(first, 0).status.value)
            val before = storedCopy(s, me.userId)!!
            assertEquals(first.sealed, before.first)
            for ((what, bad) in wrongSizes(address)) assertEquals("escrow_wrong_form", put(bad, 1).errorCode(), "$address, over a stored copy: $what")
            assertEquals(before, storedCopy(s, me.userId), "$address: the stored copy is untouched, byte for byte")
        }
    }

    @Test
    fun theReSealAfterAVersionThreeRotationStoresOnlyTheOneSizeAndARefusalLeavesTheWorkingCopy() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(seam.config(pub, ek), clock)
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val next = TestKit.Identity()
        val nextEk = MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)).publicKey
        val nextFp = specFp(next.curvePub, nextEk)
        val instanceId = s.db.read { s.instance.instanceId(it) }
        val kemHash = Bytes.toHexLower(crypto.sha256(ek))
        val v3 = Bytes.toB64(seam.frame(recovery, 8, """{"v":3,"purpose":"recovery-rotation","instanceId":"$instanceId","fromFp":"$fp","fromKem":"$kemHash","fromPqSig":"none","toFp":"$nextFp","issuedAt":1800000000000}"""))
        val oldForm = Bytes.toB64(seam.frame(recovery, 8, """{"v":2,"purpose":"recovery-rotation","instanceId":"$instanceId","fromFp":"$fp","toFp":"$nextFp","issuedAt":1800000000000}"""))
        for (address in addresses) {
            val me = Me(address)
            val first = filler(copyBytes(address), fill = 5)
            Flow.register(c, s, me, Flow.enrolAuth(s), "operator", first)
            val before = storedCopy(s, me.userId)!!
            suspend fun reseal(e: EscrowUpload, rotations: String) = s.limiter.clear().let {
                c.call(HttpMethod.Put, "/api/v1/escrow/self", """{"sealed":"${e.sealed}","fingerprint":"${e.fingerprint}","rotations":[$rotations]}""", me.token)
            }
            for ((what, bad) in wrongSizes(address, nextFp)) assertEquals("escrow_wrong_form", reseal(bad, "\"$v3\"").errorCode(), "$address, $what")
            val good = filler(copyBytes(address), nextFp, fill = 6)
            assertEquals(409, reseal(good, "").status.value, "$address: no rotation")
            assertEquals(409, reseal(good, "\"$oldForm\"").status.value, "$address: a rotation of the old form names no key of the new fingerprint")
            assertEquals(before, storedCopy(s, me.userId), "$address: every refusal leaves the working copy byte for byte")
            clock.advance(1)
            assertEquals(200, reseal(good, "\"$v3\"").status.value, address)
            assertEquals(good.sealed to nextFp, storedCopy(s, me.userId)!!.let { it.first to it.second }, "$address: replaced in one step, byte for byte")
            // The operator's download serves exactly what was stored.
            val dl = seam.reauthed(c, HttpMethod.Post, "/api/v1/admin/accounts/${me.userId}/escrow", """{"currentAuthKey":"${op.authKey}"}""", seam.fresh(s, op))
            assertEquals(200, dl.status.value, dl.bodyAsText())
            assertTrue("\"sealed\":\"${good.sealed}\"" in dl.bodyAsText(), "$address: served byte for byte")
        }
    }

    @Test
    fun theServedRecoveryKeyIsBothKeysInTheirTextFormAndCardZeroNamesTheFingerprintOverBoth() = testApplication {
        val s = TestKit.services(seam.config(pub, ek))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val r = c.call(HttpMethod.Get, "/api/v1/recovery-pubkey")
        assertEquals(200, r.status.value)
        assertEquals(Bytes.toB64(pub) + "." + Bytes.toB64(ek), r.bodyAsText(), "<x25519>.<mlkem>: 43 characters, a dot, 1,579 characters")
        assertEquals(43 + 1 + 1_579, r.bodyAsText().length)
        assertEquals(fp, s.db.read { it.queryOne("SELECT recoveryFp FROM instance_cards WHERE seq=0") { row -> row.getString(1) } })
    }

    @Test
    fun theServerRefusesToStartOnAFingerprintThatDoesNotCoverBothKeys() {
        val other = MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)).publicKey
        val base = mapOf("ANDVARI_CANONICAL_ORIGIN" to "http://127.0.0.1:8080", "ANDVARI_ENUM_SECRET" to "A".repeat(43), "ANDVARI_INSTANCE_KIND" to "private")
        fun env(text: String, f: String) = base + mapOf("ANDVARI_RECOVERY_PUBKEY" to text, "ANDVARI_RECOVERY_FINGERPRINT" to f)
        val text = Bytes.toB64(pub) + "." + Bytes.toB64(ek)
        assertEquals(fp, seam.fromEnv(env(text, fp)).recoveryFpOrNone, "control: both keys and the fingerprint over both")
        val refused = listOf(
            "the fingerprint over the X25519 key alone" to env(text, sha256Hex(pub)),
            "the fingerprint over another ML-KEM key" to env(text, specFp(pub, other)),
            "the X25519 key alone, with the fingerprint over both" to env(Bytes.toB64(pub), fp),
            "the X25519 key alone, with its own old fingerprint" to env(Bytes.toB64(pub), sha256Hex(pub)),
            "the two keys in the other order" to env(Bytes.toB64(ek) + "." + Bytes.toB64(pub), fp),
            "an ML-KEM key one byte short, under its own fingerprint" to env(Bytes.toB64(pub) + "." + Bytes.toB64(ek.copyOf(1_183)), specFp(pub, ek.copyOf(1_183))),
            "the fingerprint in capitals" to env(text, fp.uppercase()),
        )
        for ((what, e) in refused) assertFailsWith<ConfigError>(what) { seam.fromEnv(e) }
    }

    @Test
    fun aRequestNeedsItsKemKeyAndAnAnswerIsTakenOnlyAtExactly1613PlusEBytes() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(seam.config(pub, ek), clock)
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Me("ann@example.com")
        Flow.register(c, s, me, Flow.enrolAuth(s), "operator", filler(copyBytes(me.email)))
        val poll = crypto.randomBytes(32)
        val rPub = Bytes.toB64(crypto.boxKeypairFromSeed(crypto.randomBytes(32)).publicKey)
        val rKem = Bytes.toB64(MlKem768.keypairFromSeed(crypto, crypto.randomBytes(64)).publicKey)
        fun body(kem: String?) = """{"email":"${me.email}","rPub":"$rPub",""" + (kem?.let { "\"rKem\":\"$it\"," } ?: "") + """"pollHash":"${sha256Hex(poll)}","platform":"android"}"""
        for ((what, kem) in listOf("no rKem" to null, "an rKem one character short" to rKem.dropLast(1), "an rKem that is not base64url" to rKem.dropLast(1) + "=")) {
            assertEquals(400, s.limiter.clear().let { c.call(HttpMethod.Post, "/api/v1/recovery/requests", body(kem)) }.status.value, what)
        }
        assertEquals(1_579, rKem.length)
        val created = s.limiter.clear().let { c.call(HttpMethod.Post, "/api/v1/recovery/requests", body(rKem)) }
        assertEquals(202, created.status.value, created.bodyAsText())
        val reqId = WireJson.json.decodeFromString(RecoveryRequestCreated.serializer(), created.bodyAsText()).requestId
        val code = Flow.codeIn(Flow.sink(s).last { it.first == "recovery_request_code" }.third)
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/recovery/requests/$reqId/verify", """{"code":"$code"}""").status.value)
        clock.advance(Assisted.HOLD_MS)
        val hash = Bytes.toHexLower(crypto.sha256(crypto.randomBytes(32)))
        suspend fun fulfil(bytes: Int) = run {
            clock.advance(13_000) // the route takes five a minute per account
            seam.reauthed(
                c, HttpMethod.Post, "/api/v1/admin/recovery-requests/$reqId/fulfil",
                """{"sealed":"${Bytes.toB64(crypto.randomBytes(bytes))}","requestKey":"$rPub","commitHash":"$hash","currentAuthKey":"${op.authKey}"}""",
                seam.fresh(s, op),
            )
        }
        val one = answerBytes(me.email)
        for ((what, n) in listOf("the old answer's size" to 525 + e(me.email), "one byte short" to one - 1, "one byte over" to one + 1)) {
            assertEquals(400, fulfil(n).status.value, what)
        }
        val r = fulfil(one)
        assertEquals(200, r.status.value, r.bodyAsText())
    }

    /** One kit copy per account at every step, replaced in one step; a refused setup leaves it byte for byte. */
    @Test
    fun anAccountHoldsExactlyOneKitCopyAndARefusedSetupLeavesItAsItWas() = testApplication {
        val s = TestKit.services(seam.config(pub, ek))
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "ann@example.com")
        fun rows() = s.db.read { it.count("SELECT COUNT(*) FROM member_recovery WHERE userId=?", me.userId) }
        fun kitCopy() = s.db.read { it.queryOne("SELECT recoveryWrappedUvk FROM member_recovery WHERE userId=?", me.userId) { r -> r.getString(1) } }
        assertEquals(1L, rows(), "one kit copy after registration")
        val sent = Bytes.toB64(crypto.randomBytes(72))
        val refused = seam.reauthed(c, HttpMethod.Put, "/api/v1/recovery/self-setup", seam.kitSetupBody(Me(me.email), sent, Bytes.toB64(crypto.randomBytes(32))), me.token)
        assertTrue(refused.status.value in 400..499, "a setup proved by another key is refused: ${refused.status.value}")
        val before = kitCopy()
        assertEquals(1L, rows())
        assertNotEquals(sent, before, "the refused setup stored nothing")
        val ok = seam.reauthed(c, HttpMethod.Put, "/api/v1/recovery/self-setup", seam.kitSetupBody(me, sent, Bytes.toB64(crypto.randomBytes(32))), me.token)
        assertEquals(200, ok.status.value, ok.bodyAsText())
        assertEquals(1L, rows(), "still exactly one kit copy")
        assertEquals(sent, kitCopy(), "the new kit copy, byte for byte")
    }
}
