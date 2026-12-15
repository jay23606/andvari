package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The shared reader of an answer on a version-3 token (spec 04 section 7): refused with its own refusal, OLD_ANSWER, so a
 * reader can say that an earlier recovery-cli made it; its code stays `not_an_answer`. A token of another version, or a
 * version-3 text whose other parts are not in their grammar, stays NOT_AN_ANSWER.
 */
class AnswerTokenOldVersionTest {
    private val requestId = Bytes.toB64(ByteArray(16) { 0x44 })
    private val key = Bytes.toB64(ByteArray(32) { 3 })
    private val email = "alice@example.org"
    private val hash = "ab".repeat(32)

    private fun token(version: String, sealed: ByteArray, id: String = requestId, h: String = hash): String =
        listOf("andvari-answer", version, id, key, h, Bytes.toB64(sealed)).joinToString(":")

    private fun refused(text: String): AnswerRead.Refused = assertIs<AnswerRead.Refused>(AnswerToken.read(text, requestId, key, email), text.take(40))

    @Test fun aVersion3TokenIsItsOwnRefusalWithTheCodeNotAnAnswer() {
        // The old size (525 + E) and the version-4 size alike: the version decides, before the size is looked at.
        val e = (4 * email.length + 2) / 3
        for (size in listOf(525 + e, AnswerToken.sealedBytes(email))) {
            val r = refused(token(AnswerToken.OLD_VERSION, ByteArray(size) { 9 }))
            assertEquals(AnswerRefusal.OLD_ANSWER, r.refusal, "size $size")
            assertEquals("not_an_answer", r.refusal.code, "the code spec 04 names")
        }
        // Wrapped by a terminal, after the tool's other lines: still the same refusal.
        val wrapped = "Request code matches.\n" + token(AnswerToken.OLD_VERSION, ByteArray(AnswerToken.sealedBytes(email)) { 9 }).chunked(80).joinToString("\n")
        assertEquals(AnswerRefusal.OLD_ANSWER, refused(wrapped).refusal)
        // Another request's version-3 token: the version is read with the parts, before the request is compared.
        assertEquals(AnswerRefusal.OLD_ANSWER, refused(token("3", ByteArray(40) { 1 }, id = Bytes.toB64(ByteArray(16) { 0x55 }))).refusal)
        // A file's bytes take the same road.
        val file = AnswerToken.readFile(token("3", ByteArray(40) { 1 }).encodeToByteArray(), requestId, key, email)
        assertEquals(AnswerRefusal.OLD_ANSWER, assertIs<AnswerRead.Refused>(file).refusal)
    }

    @Test fun otherVersionsAndAVersion3TextOutOfGrammarStayNotAnAnswer() {
        val sealed = ByteArray(AnswerToken.sealedBytes(email)) { 9 }
        for (v in listOf("03", "2", "5", "")) assertEquals(AnswerRefusal.NOT_AN_ANSWER, refused(token(v, sealed)).refusal, "version '$v'")
        assertEquals(AnswerRefusal.NOT_AN_ANSWER, refused(token("3", sealed, h = hash.uppercase())).refusal, "a commit hash in capitals")
        assertEquals(AnswerRefusal.NOT_AN_ANSWER, refused(token("3", sealed) + ":AAAA").refusal, "seven parts")
        assertEquals(AnswerRefusal.NOT_AN_ANSWER, refused(token("3", sealed, id = Bytes.toB64(ByteArray(15) { 1 }))).refusal, "an id of 15 bytes")
        // The version-4 token still reads.
        assertIs<AnswerRead.Ok>(AnswerToken.read(token(AnswerToken.VERSION, sealed), requestId, key, email))
    }
}
