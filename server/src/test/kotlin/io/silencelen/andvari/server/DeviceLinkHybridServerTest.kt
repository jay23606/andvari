package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.silencelen.andvari.server.DeviceLinkHybridServerSeam as S

/**
 * The server's part of the device link's hybrid seal (spec 01 section 6.9, spec 03 sections 16.4 and 16.6): it cannot check
 * a seal or a MAC, so it holds the sizes, and serves back what it took exactly as it came.
 *
 * - The approval's `outer` of exactly 2,851 characters (2,138 bytes) is taken and served to the new device byte for byte;
 *   2,852 characters is `400` and the link is as it was (a later approval at the cap is taken: the control).
 * - The claim's `nKem` (1,579 characters, 1,184 bytes) is taken and served to the existing device byte for byte; a claim
 *   with no nKem, or one of 1,183 or 1,185 bytes, or a padded text, is `400` and the link stays open for a good claim.
 *
 * The cap's number is taken from the spec's own derivation and from `hybrid-sizes.json`, never from the code.
 * These cases pin required behaviour; change one only with a written security review.
 */
class DeviceLinkHybridServerTest {
    private val post = HttpMethod.Post
    private val crypto = TestKit.crypto
    private val newDeviceIp = "198.51.100.45"
    private fun b32() = Bytes.toB64(crypto.randomBytes(32))

    private fun vectorFile(name: String): String =
        listOf("../spec/test-vectors/$name", "spec/test-vectors/$name").map { File(it) }.first { it.isFile }.readText()

    /** Canonical unpadded base64url of [bytes] random bytes, the first one 0x02 as a hybrid seal's. */
    private fun outerOf(bytes: Int): String = Bytes.toB64(crypto.randomBytes(bytes).also { it[0] = 2 })

    private val kemText: String = Bytes.toB64(crypto.randomBytes(1_184))

    private fun claimJson(kem: String?): String {
        val kemPart = if (kem == null) "" else """"${S.CLAIM_KEM_FIELD}":"$kem","""
        return """{"nPub":"${b32()}",$kemPart"name":"${Grammar.nameOf("Pixel 9")!!}","platform":"android","commitN":"${"c".repeat(64)}","mac":"${b32()}"}"""
    }

    private suspend fun create(c: HttpClient, clock: MutableClock, e: Me): String {
        val linkId = Bytes.toB64(crypto.randomBytes(16))
        assertEquals(201, c.call(post, "/api/v1/device-links", """{"linkId":"$linkId","expiresAt":${clock.now() + 300_000}}""", e.token).status.value)
        return linkId
    }

    private suspend fun view(c: HttpClient, e: Me, linkId: String): JsonObject =
        Json.parseToJsonElement(c.call(HttpMethod.Get, "/api/v1/device-links/$linkId", token = e.token).bodyAsText()).jsonObject

    /** A link claimed with nKem, both nonces exchanged: ready for E's approval. The link's id and N's proof. */
    private suspend fun toApproval(c: HttpClient, clock: MutableClock, e: Me): Pair<String, String> {
        val linkId = create(c, clock, e)
        val proof = b32()
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kemText), ip = newDeviceIp).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/poll", """{"proof":"$proof"}""", ip = newDeviceIp).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/nonce", """{"nonceE":"${b32()}","proofHash":"${sha256Hex(proof)}"}""", e.token).status.value)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/reveal", """{"nonceN":"${b32()}","proof":"$proof"}""", ip = newDeviceIp).status.value)
        return linkId to proof
    }

    private fun approval(outer: String, key: String) = """{"currentAuthKey":"$key","outer":"$outer","inner":"${Bytes.toB64(crypto.randomBytes(48))}","approveMac":"${b32()}"}"""

    @Test
    fun theOuterCapIs2851_bySpecAndBySizesFile() {
        // spec 01 section 6.9: the old 1,050-byte blob less the 0x01 form's 49 is the largest plaintext, 1,001 bytes; the hybrid
        // seal adds 1 + 32 + 1,088 + 16 = 1,137; unpadded base64url of 2,138 bytes is 2,851 characters.
        val bytes = (1_050 - 49) + (1 + 32 + 1_088 + 16)
        assertEquals(2_138, bytes)
        assertEquals(2_851, (4 * bytes + 2) / 3)
        assertEquals(2_851, S.OUTER_MAX, "the server's outer cap")
        val row = Json.parseToJsonElement(vectorFile("hybrid-sizes.json")).jsonObject.getValue("caps").jsonArray
            .map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "OUTER_MAX" }
        assertEquals(S.OUTER_MAX, row.getValue("new").jsonPrimitive.int)
        assertEquals(S.OUTER_MAX, row.getValue("atLimit").jsonPrimitive.int)
        assertEquals(S.OUTER_MAX + 1, row.getValue("onePast").jsonPrimitive.int)
        assertEquals(bytes, row.getValue("bytes").jsonPrimitive.int)
        assertEquals(2_851, outerOf(2_138).length)
        assertEquals(2_852, outerOf(2_139).length)
    }

    @Test
    fun anOuterAtTheCapIsServedByteForByte_onePastIs400_andTheLinkIsAsItWas() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val e = Flow.member(c, s, "e@example.com")
        val (linkId, proof) = toApproval(c, clock, e)

        val over = c.proved(post, "/api/v1/device-links/$linkId/approve", approval(outerOf(2_139), e.authKey), e.token)
        assertEquals(400, over.status.value, "2,852 characters is refused")
        val polled = c.call(post, "/api/v1/device-links/$linkId/poll", """{"proof":"$proof"}""", ip = newDeviceIp).bodyAsText()
        assertFalse(polled.contains("\"outer\""), "nothing of the refused approval is served")

        val atCap = outerOf(2_138)
        assertEquals(200, c.proved(post, "/api/v1/device-links/$linkId/approve", approval(atCap, e.authKey), e.token).status.value, "2,851 characters is taken")
        val served = Json.parseToJsonElement(c.call(post, "/api/v1/device-links/$linkId/poll", """{"proof":"$proof"}""", ip = newDeviceIp).bodyAsText()).jsonObject
        assertEquals(atCap, served.getValue("outer").jsonPrimitive.content, "served byte for byte")
    }

    @Test
    fun theClaimsNKemIsServedByteForByte() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val e = Flow.member(c, s, "e@example.com")
        val linkId = create(c, clock, e)
        assertEquals(1_579, kemText.length)
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kemText), ip = newDeviceIp).status.value)
        val claim = view(c, e, linkId).getValue("claim").jsonObject
        assertEquals(kemText, claim.getValue(S.CLAIM_KEM_FIELD).jsonPrimitive.content)
    }

    @Test
    fun aClaimWithoutAWellFormedNKemIs400_andTheLinkStaysOpenForAGoodClaim() = testApplication {
        val clock = MutableClock()
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val e = Flow.member(c, s, "e@example.com")
        val linkId = create(c, clock, e)
        for ((what, kem) in listOf(
            "no nKem (a build before the hybrid seal)" to null,
            "1,183 bytes" to Bytes.toB64(crypto.randomBytes(1_183)),
            "1,185 bytes" to Bytes.toB64(crypto.randomBytes(1_185)),
            "a padded text" to "$kemText=",
            "an empty text" to "",
        )) {
            assertEquals(400, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kem), ip = newDeviceIp).status.value, what)
            assertFalse(view(c, e, linkId).containsKey("claim") && view(c, e, linkId)["claim"] is JsonObject, "$what: nothing was stored")
        }
        assertEquals(200, c.call(post, "/api/v1/device-links/$linkId/claim", claimJson(kemText), ip = newDeviceIp).status.value, "the good claim, after them")
        assertTrue(view(c, e, linkId)["claim"] is JsonObject)
    }
}
