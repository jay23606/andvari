package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Row 96 says whether its commit retired an old-form recovery kit (spec 03 §2.2): `kitRetired: true` in the answer only
 * when the account had a kit row in the old form, which the commit retired; no kit, or a kit already in the signing
 * form, leaves the field out. The answer that ends with `403 link_required` (the swap stands, no session) says it the
 * same way, so the command can tell the person to make a new kit only when the old one really stopped.
 */
class UpgradeKitRetiredAnswerTest {
    private val post = HttpMethod.Post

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

    private fun fields(body: String): JsonObject = WireJson.json.parseToJsonElement(body).jsonObject

    private fun requireLink(s: Services, userId: String) {
        s.db.tx { it.exec("UPDATE users SET requireLink=1 WHERE userId=?", userId) }
    }

    @Test
    fun anOldFormKit_isSaidRetiredInTheSessionAnswer() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val a = SigninKit.seedLegacy(s, "old-kit-answer@example.org")
        SigninKit.legacyKit(s, a.userId)
        val r = commit(client, s, a)
        assertEquals(200, r.status, r.body)
        assertEquals("true", fields(r.body)["kitRetired"]?.jsonPrimitive?.content, r.body)
    }

    @Test
    fun noKit_orASigningFormKit_leavesTheFieldOut() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val none = SigninKit.seedLegacy(s, "no-kit-answer@example.org")
        val signing = SigninKit.seedLegacy(s, "signing-kit-answer@example.org")
        SigninKit.signingKit(s, signing.userId)
        for (a in listOf(none, signing)) {
            val r = commit(client, s, a)
            assertEquals(200, r.status, r.body)
            assertFalse("kitRetired" in fields(r.body), "${a.email}: ${r.body}")
        }
    }

    @Test
    fun theLinkRequiredAnswer_saysAnOldFormKitRetired_andNothingElse() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val old = SigninKit.seedLegacy(s, "old-kit-linked@example.org")
        SigninKit.legacyKit(s, old.userId)
        requireLink(s, old.userId)
        val none = SigninKit.seedLegacy(s, "no-kit-linked@example.org")
        requireLink(s, none.userId)

        val r = commit(client, s, old)
        assertEquals(403, r.status, r.body)
        assertTrue("\"link_required\"" in r.body, r.body)
        assertEquals("true", fields(r.body)["kitRetired"]?.jsonPrimitive?.content, r.body)

        val n = commit(client, s, none)
        assertEquals(403, n.status, n.body)
        assertTrue("\"link_required\"" in n.body, n.body)
        assertFalse("kitRetired" in fields(n.body), n.body)
    }
}
