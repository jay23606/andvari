package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AssistedRecovery
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The shared reader of an answer token at version 4 (spec 04 section 7 step 3, "Reading an answer", items 4 to 6): six
 * parts, each in its grammar, `andvari-answer` and `4` exactly; then this request's id (the reader names the id another
 * request's token carries) and this request's key; then exactly `1,613 + E` bytes for the request's address, measured as
 * the item says when the text is not canonical. A `:3` token is `not_an_answer`. A few rows of items 1 to 3 pin that a
 * token a terminal wrapped is still read.
 *
 * The sealed parts are random bytes of the right length: the reader opens nothing.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class AnswerTokenV4RowsTest {
    private val crypto = createCryptoProvider()
    private val gaps = RecoveryGapsSeam
    private val requestId = Bytes.toB64(crypto.randomBytes(16))
    private val otherRequestId = Bytes.toB64(crypto.randomBytes(16))
    private val requestKey = Bytes.toB64(crypto.boxKeypairFromSeed(crypto.randomBytes(32)).publicKey)
    private val otherRequestKey = Bytes.toB64(crypto.boxKeypairFromSeed(crypto.randomBytes(32)).publicKey)
    private val hash = AssistedRecovery.commitHash(crypto, crypto.randomBytes(32))

    private fun token(sealed: String, version: String = "4", id: String = requestId, key: String = requestKey, h: String = hash): String =
        listOf("andvari-answer", version, id, key, h, sealed).joinToString(":")

    private fun sealedOf(bytes: Int): String = Bytes.toB64(crypto.randomBytes(bytes))

    /** The base64url text of [bytes] bytes whose unused trailing bits are not zero: not canonical, the same length. */
    private fun nonCanonicalOf(bytes: Int): String {
        val text = sealedOf(bytes)
        require(text.length % 4 != 0) { "test rig: $bytes bytes leave no unused bits" }
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val last = alphabet.indexOf(text.last())
        return text.dropLast(1) + alphabet[last or 1]
    }

    private fun read(text: String, email: String) = gaps.readAnswer(text, requestId, requestKey, email)

    private fun says(code: String, text: String, email: String, what: String) = assertEquals(code, read(text, email).code, what)

    @Test
    fun theOneSizeIs1613PlusE_forAddressesOfSeveralLengths() {
        for ((email, size) in listOf("a@b.co" to 1_613 + 8, "ann@example.com" to 1_613 + 20, "seventeen@exa.com" to 1_636, "a.rather.longer.address@example.org" to 1_613 + 47)) {
            assertEquals(size, RecoverySpec.answerPartBytes(email), "$email: the spec's arithmetic")
            assertEquals(size, RecoveryCopyTestSeam.answerSealedBytes(email), "$email: the product's one size")
            val sealed = sealedOf(size)
            val r = read(token(sealed), email)
            assertNull(r.code, "$email: a version-4 token of exactly 1,613 + E bytes is read")
            assertEquals(listOf(requestId, requestKey, hash, sealed), r.parts, "$email: the reader yields exactly the four parts")
            says("answer_cut_short", token(sealedOf(size - 1)), email, "$email: one byte short")
            says("answer_too_long", token(sealedOf(size + 1)), email, "$email: one byte long")
            says("answer_cut_short", token(sealedOf(RecoverySpec.oldAnswerPartBytes(email))), email, "$email: the size before the hybrid seal")
        }
    }

    @Test
    fun aTextThatIsNotCanonicalIsMeasuredByItsCharacters() {
        val email = "ann@example.com"
        val size = RecoverySpec.answerPartBytes(email)
        assertNull(read(token(sealedOf(size)), email).code, "control")
        says("not_an_answer", token(nonCanonicalOf(size)), email, "the exact length, not canonical")
        says("answer_cut_short", token(nonCanonicalOf(size - 2)), email, "shorter, not canonical")
        says("answer_too_long", token(nonCanonicalOf(size + 1)), email, "longer, not canonical")
        says("not_an_answer", token(sealedOf(size) + "="), email, "padding is not a base64url character")
    }

    @Test
    fun sixPartsInTheirGrammar_version4Only() {
        val email = "ann@example.com"
        val sealed = sealedOf(RecoverySpec.answerPartBytes(email))
        assertNull(read(token(sealed), email).code, "control")
        says("not_an_answer", listOf("andvari-answer", "4", requestId, requestKey, sealed).joinToString(":"), email, "five parts")
        says("not_an_answer", token(sealed) + ":AAAA", email, "seven parts")
        says("not_an_answer", token(sealed, version = "3"), email, "a :3 token of the version-4 size")
        says("not_an_answer", token(sealedOf(RecoverySpec.oldAnswerPartBytes(email)), version = "3"), email, "a :3 token of its own old size")
        says("not_an_answer", token(sealed, version = "5"), email, "version 5")
        says("not_an_answer", token(sealed, version = "04"), email, "version 04")
        says("not_an_answer", token(sealed, version = ""), email, "no version")
        says("not_an_answer", "Andvari-answer" + token(sealed).removePrefix("andvari-answer"), email, "another case of the prefix")
        says("not_an_answer", token(sealed, id = Bytes.toB64(crypto.randomBytes(15))), email, "a request id of 15 bytes")
        says("not_an_answer", token(sealed, key = Bytes.toB64(crypto.randomBytes(31))), email, "a request key of 31 bytes")
        says("not_an_answer", token(sealed, h = hash.uppercase()), email, "the commit hash in upper case")
        says("not_an_answer", token(sealed, h = hash.drop(1)), email, "a commit hash of 63 hex")
        says("not_an_answer", token(""), email, "an empty sealed part")
    }

    @Test
    fun thisRequestThenThisRequestsKey_beforeTheSize() {
        val email = "ann@example.com"
        val size = RecoverySpec.answerPartBytes(email)
        val sealed = sealedOf(size)
        assertNull(read(token(sealed), email).code, "control")
        val other = read(token(sealed, id = otherRequestId), email)
        assertEquals("answer_other_request", other.code, "another request's token")
        assertEquals(otherRequestId, other.namedRequest, "the reader names the id the token carries")
        says("answer_other_request_key", token(sealed, key = otherRequestKey), email, "this request's id with another request's key")
        says("answer_other_request", token(sealed, id = otherRequestId, key = otherRequestKey), email, "another id and another key: the id first")
        says("answer_other_request", token(sealedOf(size - 1), id = otherRequestId), email, "another request and the wrong size: the request first")
        says("answer_other_request_key", token(sealedOf(size + 1), key = otherRequestKey), email, "another key and the wrong size: the key first")
        says("not_an_answer", token(sealed, version = "3", id = otherRequestId), email, "a :3 token of another request: the parts first")
    }

    @Test
    fun aWrappedTokenIsRead_andTextAfterItIsNot() {
        val email = "ann@example.com"
        val sealed = sealedOf(RecoverySpec.answerPartBytes(email))
        val t = token(sealed)
        assertNull(read(t, email).code, "control")
        assertNull(read(t.chunked(80).joinToString("\n"), email).code, "wrapped every 80 characters")
        assertNull(read(t.chunked(17).joinToString("\r\n"), email).code, "wrapped inside its head as well")
        assertNull(read("Answer for ann@example.com:\n\n" + t + "\n", email).code, "lines before the token are passed over")
        assertNull(read("\uFEFF" + t, email).code, "a byte-order mark first")
        says("not_an_answer", t + "\nuser@host:~$ ", email, "a shell prompt after the token")
        says("not_an_answer", t + "\n" + t, email, "two tokens")
        says("answer_bare", sealed, email, "the sealed part alone")
        says("answer_is_the_copy", "{\"encryptedIdentitySeed\":\"x\"}", email, "the recovery copy")
        says("answer_empty", " \t\r\n", email, "white space only")
    }
}
