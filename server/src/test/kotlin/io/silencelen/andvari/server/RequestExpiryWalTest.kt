package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.trust.AssistedRecovery
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Spec 04 §3: an answered recovery request that runs out is removed by the janitor's pass, its sealed answer with it,
 * and the pass then flushes and truncates the write-ahead file, so neither that answer nor the one a repeated upload
 * replaced can be carved from the live database file or its write-ahead file. The last check reads the files only after
 * the pass, and the test makes no checkpoint of its own. The controls find both answers before the pass, and after it the request
 * gone and a text the pass keeps.
 */
class RequestExpiryWalTest {

    @Test fun afterTheJanitorRemovesAnAnsweredRequestThatRanOutNeitherFileHoldsItsAnswers() = keyChangeWalTest {
        val ivy = memberWithOperatorRecovery("ivy@example.com")
        val kept = wrap("the password wrap, which the pass keeps")
        // Before the request: a password change voids every pending request.
        ok(changePassword(ivy, kept.text), "the password change")
        val request = openRequest(ivy)
        val first = answer(ivy, "the first answer")
        fulfil(request, first.text, TestKit.crypto.randomBytes(32))
        val second = answer(ivy, "the answer that replaced it")
        ok(uploadAgain(request, second.text, TestKit.crypto.randomBytes(32)), "the repeated upload")
        assertEquals(listOf(first.name, second.name), found(first, second), "control: before the pass the files hold both answers")
        // An answered request runs out 30 days after its hold ended, and the janitor's next pass removes it.
        clock.advance(Assisted.AFTER_HOLD_TTL_MS)
        s.janitor.sweep(clock.now())
        assertEquals(0L, s.db.read { it.count("SELECT COUNT(*) FROM recovery_requests WHERE requestId=?", request.id) }, "control: the pass removed the request")
        assertEquals(listOf(kept.name), found(kept), "control: after the pass the files hold the password wrap")
        assertEquals(emptyList(), found(first, second), "old texts left in the files after the janitor's pass: ${whereFound(first, second)}")
    }
}

/**
 * The operator's upload for [r] made again, with the clock where it is: [answer] replaces the stored answer, with the
 * hash of [commit] (`POST /admin/recovery-requests/{requestId}/fulfil`, "an upload can be repeated").
 */
private suspend fun KeyChangeWalWorld.uploadAgain(r: KeyChangeWalRequest, answer: String, commit: ByteArray): HttpResponse {
    val hash = AssistedRecovery.commitHash(TestKit.crypto, commit)
    val body = """{"sealed":"$answer","requestKey":"${r.requestKey}","commitHash":"$hash","currentAuthKey":"${op.authKey}"}"""
    return c.proved(HttpMethod.Post, "/api/v1/admin/recovery-requests/${r.id}/fulfil", body, tokenOf(op))
}
