package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/**
 * Once the upgrade (row 96) retires an old-form recovery kit, nothing confirms that row again: not its old `pieceId`,
 * not an empty body from the device that set the kit up. The confirm route takes only a kit row in the signing form,
 * and the retire drops the row's piece id and setup device, so the account never again reads as having a confirmed kit
 * it cannot use.
 */
class RetiredKitConfirmTest {
    private val post = HttpMethod.Post
    private val confirm = "/api/v1/recovery/self/confirm"

    /** Rows 95 and 96 for [a], every part right; returns row 96's status. */
    private suspend fun commit(c: HttpClient, s: Services, a: SigninKit.Acct): Int {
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
        return SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, proof)).status
    }

    private data class KitState(val verifier: String?, val pieceId: String?, val setupDevice: String?, val confirmed: Boolean)

    private fun kitState(s: Services, userId: String): KitState = s.db.read { c ->
        val row = c.queryOne("SELECT recoveryVerifier,pieceId,setupDeviceId FROM member_recovery WHERE userId=?", userId) {
            Triple(it.getString(1), it.getString(2), it.getString(3))
        }
        val confirmed = c.queryOne("SELECT recoveryConfirmed FROM users WHERE userId=?", userId) { it.getInt(1) } == 1
        KitState(row?.first, row?.second, row?.third, confirmed)
    }

    /** An account with an old-form kit set up by a device of its own, upgraded; returns the old piece id and that device. */
    private suspend fun upgradedWithOldKit(c: HttpClient, s: Services, email: String): Triple<SigninKit.Acct, String, String> {
        val a = SigninKit.seedLegacy(s, email)
        SigninKit.legacyKit(s, a.userId)
        val (setupDevice, _) = SigninKit.mintSession(s, a.userId)
        s.db.tx { it.exec("UPDATE member_recovery SET setupDeviceId=? WHERE userId=?", setupDevice, a.userId) }
        val oldPiece = kitState(s, a.userId).pieceId!!
        assertEquals(200, commit(c, s, a))
        return Triple(a, oldPiece, setupDevice)
    }

    @Test
    fun aRetiredKit_isNotConfirmedByItsOldPieceId() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val (a, oldPiece, _) = upgradedWithOldKit(client, s, "retired-kit-piece@example.org")
        val before = kitState(s, a.userId)
        assertEquals(VerifierForm.RETIRED, before.verifier)
        val (_, token) = SigninKit.mintSession(s, a.userId)
        s.limiter.clear()
        val r = client.call(post, confirm, "{\"pieceId\":\"$oldPiece\"}", token)
        assertEquals(409, r.status.value, r.bodyAsText())
        assertEquals("recovery_piece_stale", r.errorCode())
        assertEquals(before, kitState(s, a.userId))
        assertEquals(false, kitState(s, a.userId).confirmed)
    }

    @Test
    fun aRetiredKit_isNotConfirmedByAnEmptyBodyFromItsSetupDevice() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val (a, _, setupDevice) = upgradedWithOldKit(client, s, "retired-kit-empty@example.org")
        val before = kitState(s, a.userId)
        val token = s.db.tx { c -> s.sessions.issue(c, a.userId, setupDevice, "linux", passwordLogin = true).accessToken }
        s.limiter.clear()
        val r = client.call(post, confirm, "{}", token)
        assertEquals(409, r.status.value, r.bodyAsText())
        assertEquals("recovery_piece_stale", r.errorCode())
        assertEquals(before, kitState(s, a.userId))
        assertEquals(false, kitState(s, a.userId).confirmed)
    }

    @Test
    fun theRetire_dropsThePieceIdAndTheSetupDevice() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val (a, oldPiece, _) = upgradedWithOldKit(client, s, "retired-kit-row@example.org")
        val after = kitState(s, a.userId)
        assertEquals(VerifierForm.RETIRED, after.verifier)
        assertNotEquals(oldPiece, after.pieceId)
        assertNull(after.setupDevice)
        assertEquals(false, after.confirmed)
    }
}
