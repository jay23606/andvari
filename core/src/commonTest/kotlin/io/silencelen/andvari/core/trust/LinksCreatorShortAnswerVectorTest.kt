package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinRig as R

/**
 * The creator's order on a short answer (spec 03 section 15.9, "Creator"): the frame's magic is read first, then the
 * plaintext is split into `frame || ek`. So an answer whose plaintext is too short for a frame and a key is
 * `unknown_format` when it does not start with the frame magic, and `bad_frame` when it does.
 *
 * Over `spec/test-vectors/links.json`'s creator rows: every row whose answer opens to a plaintext shorter than the
 * smallest frame plus the key expects that verdict (the magic read here by hand), rows of both kinds exist, and the
 * creator's shared reader gives each its verdict. Change an assertion only with a written security review.
 */
class LinksCreatorShortAnswerVectorTest {
    private val crypto = R.crypto
    private val v = Json.parseToJsonElement(readVector("links.json")).jsonObject

    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.o(k: String) = getValue(k).jsonObject

    /** A user id that is nobody's: the short answers are refused before any address is read. */
    private val someone = "0".repeat(8) + "-0000-4000-8000-" + "0".repeat(11) + "1"

    /** The smallest frame (header, signer, signature, a two-byte statement) plus the carried key. */
    private val shortest = 101 + 2 + R.EK_BYTES

    private fun startsWithMagic(b: ByteArray) =
        b.size >= 4 && b[0] == 0x61.toByte() && b[1] == 0x76.toByte() && b[2] == 0x73.toByte() && b[3] == 0x02.toByte()

    @Test fun aShortAnswerIsJudgedByItsMagicFirst() {
        val seen = HashSet<String>()
        for (r in v.getValue("creator").jsonArray.map { it.jsonObject }) {
            val name = r.s("name")
            val served = r.o("served")
            val record = (r["records"] as? JsonObject)?.get(served.s("linkId")) as? JsonObject ?: continue
            val secret = Bytes.fromB64(record.s("secretB64"))
            val envelope = Bytes.fromB64(served.s("answer"))
            val plaintext = runCatching { KeyedLinks.openAnswerEnvelope(crypto, secret, envelope) }.getOrNull() ?: continue
            if (plaintext.size >= shortest) continue
            val expected = r.o("expect").s("verdict")
            val magic = startsWithMagic(plaintext)
            assertEquals(if (magic) "bad_frame" else "unknown_format", expected, "$name: ${plaintext.size} bytes, magic $magic")
            seen += expected
            val got = LinkAnswer.open(
                crypto, secret, record.s("offerHash"), someone, ByteArray(32), ByteArray(32), envelope,
                served.s("answererUserId"),
            )
            assertEquals(expected, assertIs<Checked.Refused<LinkVerdict>>(got, name).verdict.code, name)
        }
        assertTrue("unknown_format" in seen, "a creator row: a short answer without the frame magic")
        assertTrue("bad_frame" in seen, "a creator row: a short answer with the frame magic")
    }
}
