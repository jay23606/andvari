package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.MemberRecovery
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.KitUpgradeSteps.kitVerify
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An old-form recovery kit the upgrade's commit retires leaves no wrap of the account key (spec 03 §2.2, spec 04 §3): the
 * kit row's `recoveryWrappedUvk` is overwritten with fresh random bytes of the same length, which the old kit's secret
 * does not open, and the write-ahead file is truncated as at a kit rotation, so the old wrap is in neither live file.
 * The kit's other fields are as before (the retired value, a new piece id, no setup device), the mail still names the
 * retired kit, and the kit's road refuses the row as it did. An upgrade with no kit row, or with a kit in the signing
 * form, leaves the kit's wrap as it was.
 */
class UpgradeRetiredKitWrapTest {
    private val post = HttpMethod.Post

    /** An old-form kit of [userId] whose wrap is a real kit wrap of a fresh account key. */
    private class OldKit(val recoveryAuthKey: String, val piece: MemberRecovery.Piece, val pieceId: String)

    private fun oldKit(s: Services, userId: String): OldKit {
        val piece = MemberRecovery.generate(TestKit.crypto, userId, TestKit.crypto.randomBytes(32))
        val rak = SigninKit.b64(SigninKit.random(32))
        val pieceId = ServerCrypto.newToken()
        s.db.tx { c ->
            c.exec(
                "INSERT INTO member_recovery(userId,recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId,updatedAt) VALUES(?,?,?,?,?,?)",
                userId, piece.recoveryWrappedUvk, ServerCrypto.hashVerifier(rak), pieceId, null, s.clock.now(),
            )
        }
        return OldKit(rak, piece, pieceId)
    }

    private class KitRow(val wrap: String, val verifier: String, val pieceId: String, val setupDeviceId: String?)

    private fun kitRow(s: Services, userId: String): KitRow? = s.db.read { c ->
        c.queryOne("SELECT recoveryWrappedUvk,recoveryVerifier,pieceId,setupDeviceId FROM member_recovery WHERE userId=?", userId) {
            KitRow(it.getString(1), it.getString(2), it.getString(3), it.getString(4))
        }
    }

    /** Whether either live file of the database (the file and its write-ahead file) holds [text]'s exact bytes. */
    private fun inFiles(s: Services, text: String): Boolean =
        listOf(File(s.config.dbPath), File(s.config.dbPath + "-wal")).filter { it.exists() }
            .any { String(it.readBytes(), Charsets.ISO_8859_1).contains(text) }

    /** Rows 95 and 96 for [a], every part right; row 96's answer whatever its status. */
    private suspend fun commit(c: HttpClient, s: Services, a: SigninKit.Acct): SigninKit.Answer {
        s.limiter.clear()
        val r95 = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
        val text = r95.bodyAsText()
        assertEquals(200, r95.status.value, "row 95: $text")
        val t = WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
        val keys = SigninKit.newKeys()
        val origin = s.config.canonicalOrigin
        val frame = SigninKit.b64(
            SigninKit.frame(
                a.identity.sign.publicKey, a.identity.sign.privateKey, SigninSpec.UPGRADE_CODE,
                SigninKit.upgradeStatement(a.userId, origin, keys.pubB64, t, s.clock.now()),
            ),
        )
        val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
        val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"${keys.pubB64}\",\"statement\":\"$frame\",$device}"
        val proof = SigninKit.proofOver(keys, SigninSpec.P_UPGRADE, origin, a.email, SigninKit.unb64(t), body)
        s.limiter.clear()
        return SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof))
    }

    /** The checks every retire passes: the wrap replaced, the old secret opens nothing, the other fields as today. */
    private fun assertRetired(s: Services, a: SigninKit.Acct, kit: OldKit, what: String) {
        val old = kit.piece.recoveryWrappedUvk
        val row = assertNotNull(kitRow(s, a.userId), "$what: the kit row stays")
        assertNotEquals(old, row.wrap, "$what: the stored wrap is no longer the old one")
        assertEquals(Bytes.fromB64(old).size, Bytes.fromB64(row.wrap).size, "$what: the new value has the old wrap's decoded length")
        assertNotNull(Grammar.b64Bytes(row.wrap, 1, Caps.KEY_ENVELOPE), "$what: the new value keeps a wrap's shape")
        assertFailsWith<Throwable>("$what: the old kit's secret opens the stored value") {
            MemberRecovery.openUvk(TestKit.crypto, kit.piece.recoverySecret, row.wrap, a.userId)
        }
        assertTrue(!inFiles(s, old), "$what: the old wrap is still in the database file or its write-ahead file")
        assertEquals(VerifierForm.RETIRED, row.verifier, "$what: the kit row holds the retired value")
        assertNotEquals(kit.pieceId, row.pieceId, "$what: a new piece id")
        assertNull(row.setupDeviceId, "$what: no setup device")
    }

    @Test
    fun aRetiredOldFormKit_leavesNoWrapOfTheAccountKey_andTheOldWrapIsInNeitherFile() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "retired-wrap@example.org")
        val kit = oldKit(s, a.userId)
        // Controls: the old kit's secret opens the stored wrap, and the files hold it.
        assertContentEquals(
            MemberRecovery.openUvk(TestKit.crypto, kit.piece.recoverySecret, kitRow(s, a.userId)!!.wrap, a.userId),
            MemberRecovery.openUvk(TestKit.crypto, kit.piece.recoverySecret, kit.piece.recoveryWrappedUvk, a.userId),
        )
        assertTrue(inFiles(s, kit.piece.recoveryWrappedUvk), "control: before the upgrade the files hold the old wrap")

        val r = commit(client, s, a)
        assertEquals(200, r.status, r.body)
        assertEquals("true", WireJson.json.parseToJsonElement(r.body).jsonObject["kitRetired"]?.jsonPrimitive?.content, r.body)
        assertRetired(s, a, kit, "after the upgrade")
        val mail = Flow.sink(s).single { it.first == SIGN_IN_UPGRADED && it.second == a.email }.third
        assertTrue("your old recovery kit no longer works" in mail, "the mail still names the retired kit: $mail")
    }

    @Test
    fun theLinkRequiredCommit_retiresTheWrapTheSameWay() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "retired-wrap-linked@example.org")
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", a.userId) }
        val kit = oldKit(s, a.userId)
        assertTrue(inFiles(s, kit.piece.recoveryWrappedUvk), "control: before the upgrade the files hold the old wrap")

        val r = commit(client, s, a)
        assertEquals(403, r.status, r.body)
        assertTrue("\"link_required\"" in r.body, r.body)
        assertRetired(s, a, kit, "after the link-required upgrade")
    }

    @Test
    fun theKitRoad_refusesTheRetiredRow_asToday() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "retired-wrap-road@example.org")
        val kit = oldKit(s, a.userId)
        assertEquals(200, commit(client, s, a).status)
        val oldKey = kitVerify(client, s, a.email, kit.recoveryAuthKey)
        assertEquals(401, oldKey.status, "row 32 with the old kit's key: ${oldKey.body}")
        assertTrue("\"invalid_credentials\"" in oldKey.body, oldKey.body)
        assertTrue(kitRow(s, a.userId)!!.wrap !in oldKey.body, "the retired row's value is never served")
        s.limiter.clear()
        val noProof = SigninKit.answer(client.call(post, SigninSpec.RECOVERY_VERIFY, "{\"email\":\"${a.email}\"}"))
        assertEquals(401, noProof.status, "row 32 by the proof road: ${noProof.body}")
        assertTrue("\"invalid_credentials\"" in noProof.body, noProof.body)
    }

    @Test
    fun noKitRow_orASigningFormKit_isLeftAsItWas() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val none = SigninKit.seedLegacy(s, "no-kit-wrap@example.org")
        val signing = SigninKit.seedLegacy(s, "signing-kit-wrap@example.org")
        SigninKit.signingKit(s, signing.userId)
        val before = kitRow(s, signing.userId)!!

        assertEquals(200, commit(client, s, none).status)
        assertNull(kitRow(s, none.userId), "no kit row is made")
        assertEquals(200, commit(client, s, signing).status)
        val after = kitRow(s, signing.userId)!!
        assertEquals(listOf(before.wrap, before.verifier, before.pieceId), listOf(after.wrap, after.verifier, after.pieceId), "the signing-form kit stays")
    }
}
