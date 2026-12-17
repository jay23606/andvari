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

/**
 * Spec 03 §12: the verify's answer (row 32) carries the account's role, read from the account row the verify reads:
 * `operator` for the server's operator account, `member` for every other account.
 */
class KitVerifyRoleTest {

    /** The `role` of [me]'s verify answer, as it stands in the answer's JSON (null when the answer has none). */
    private suspend fun roleIn(c: HttpClient, me: Me): String? {
        val r = c.kitProved(HttpMethod.Post, "/api/v1/recovery/self/verify", """{"email":"${me.email}","recoveryAuthKey":"${me.recoveryAuthKey}"}""")
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["role"]?.jsonPrimitive?.content
    }

    @Test fun theAnswerCarriesTheAccountsRole_operatorAndMember() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        assertEquals("operator", roleIn(c, op), "the operator account's answer")
        assertEquals("member", roleIn(c, me), "a member's answer")
    }
}
