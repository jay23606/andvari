package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A public key the server would store as a sign-in key passes the shared key check, or the request is answered
 * `400 bad_auth_pub` and nothing is written (spec 01 §3, spec 03 rows 8, 21, 96).
 */
class BadAuthPubTest {
    private val post = HttpMethod.Post

    companion object {
        /** Keys the check refuses: small-order (the neutral point, an order-8 point), y >= p, and a wrong length. */
        val BAD_KEYS: List<String> = listOf(
            "0100000000000000000000000000000000000000000000000000000000000000",
            "26e8958fc2b227b045c3f489f2ef98f0d5dfac05d3c63339b13802886d53fc05",
            "f0ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff",
        ).map { SigninKit.b64(hexToBytes(it)) } + SigninKit.b64(ByteArray(31) { 9 })

        private fun hexToBytes(h: String) = ByteArray(h.length / 2) { h.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    @Test
    fun theUpgradeCommit_refusesABadNewAuthPub_andWritesNothing() = testApplication {
        val s = TestKit.services(clock = MutableClock())
        application { andvariModule(s) }
        val c = client
        val a = SigninKit.seedLegacy(s, "bad-pub-upgrade@example.org")
        val before = SigninKit.snapshot(s, a.userId)
        for (bad in BAD_KEYS) {
            s.limiter.clear()
            val r95 = c.call(post, SigninSpec.UPGRADE_VERIFY, "{\"email\":\"${a.email}\",\"authKey\":\"${a.authKey}\"}")
            val text = r95.bodyAsText()
            assertEquals(200, r95.status.value, "row 95: $text")
            val t = WireJson.json.parseToJsonElement(text).jsonObject["upgradeTicket"]!!.jsonPrimitive.content
            val device = "\"device\":{\"platform\":\"linux\",\"name\":\"cli\",\"deviceSecret\":\"${SigninKit.b64(SigninKit.random(32))}\"}"
            val body = "{\"upgradeTicket\":\"$t\",\"newAuthPub\":\"$bad\",\"statement\":\"AAAA\",$device}"
            s.limiter.clear()
            val r96 = SigninKit.answer(SigninKit.send(c, post, SigninSpec.UPGRADE_COMMIT, body, null))
            assertEquals(400, r96.status, "row 96 with newAuthPub $bad: ${r96.body}")
            assertTrue("\"bad_auth_pub\"" in r96.body, r96.body)
        }
        assertEquals(before, SigninKit.snapshot(s, a.userId), "nothing was written")
    }
}
