package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.silencelen.andvari.server.GrantSizeTestSeam as S

/**
 * The server's size checks of a grant with the hybrid seal (spec 01 section 6.9 row 1, spec 03 section 10.2):
 * the `add`'s `grant` side data of exactly 3,551 characters (2,663 bytes) is taken, stored and served back as it came; one
 * byte more (3,552 characters) is `400 bad_grant` and nothing is stored; the route's body cap holds a largest append.
 *
 * The cap's number is taken from the spec's own derivation and from `hybrid-sizes.json`, never from the code.
 * These cases pin required behaviour; change one only with a written security review.
 */
class GrantSizeHybridTest {
    private val crypto = TestKit.crypto
    private fun b16() = Bytes.toB64(crypto.randomBytes(16))
    private fun sign(me: Me, e: LogEntry): String = Bytes.toB64(VaultLog.sign(crypto, me.identity.sign, e))

    private suspend fun HttpClient.append(me: Me, vaultId: String, frame: String, side: String = ""): HttpResponse =
        call(HttpMethod.Post, "/api/v1/vaults/$vaultId/log", """{"entry":"$frame"$side}""", me.token)

    /** A `grant` side field of exactly [bytes] bytes: canonical unpadded base64url, first byte 0x02 as a hybrid seal's. */
    private fun grantOf(bytes: Int): String = Bytes.toB64(crypto.randomBytes(bytes).also { it[0] = 2 })

    private fun vectorFile(name: String): String =
        listOf("../spec/test-vectors/$name", "spec/test-vectors/$name").map { File(it) }.first { it.isFile }.readText()

    @Test
    fun theCapIs3551_bySpecAndBySizesFile() {
        // spec 01 section 6.9 row 1: the old 1,575-byte blob less the 0x01 form's 49 is the largest plaintext, 1,526 bytes; the
        // hybrid seal adds 1 + 32 + 1,088 + 16 = 1,137; unpadded base64url of 2,663 bytes is 3,551 characters.
        val bytes = (1_575 - 49) + (1 + 32 + 1_088 + 16)
        assertEquals(2_663, bytes)
        assertEquals(3_551, (4 * bytes + 2) / 3)
        assertEquals(3_551, S.GRANT_MAX, "the server's grant cap")
        val row = Json.parseToJsonElement(vectorFile("hybrid-sizes.json")).jsonObject.getValue("caps").jsonArray
            .map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "GRANT_MAX" }
        assertEquals(S.GRANT_MAX, row.getValue("new").jsonPrimitive.int)
        assertEquals(S.GRANT_MAX, row.getValue("atLimit").jsonPrimitive.int)
        assertEquals(S.GRANT_MAX + 1, row.getValue("onePast").jsonPrimitive.int)
        assertEquals(bytes, row.getValue("bytes").jsonPrimitive.int)
        assertEquals(3_551, grantOf(2_663).length)
        assertEquals(3_552, grantOf(2_664).length)
    }

    @Test
    fun theLogRoutesBodyCapHoldsTheLargestAppend() {
        // The largest entry (1,500 characters) and the largest grant beside it, with the JSON around them.
        val largest = """{"entry":"${"A".repeat(VaultLogs.ENTRY_MAX)}","grant":"${grantOf(2_663)}"}""".length
        val cap = bodyCapBytes("/api/v1/vaults/${uuid()}/log")
        assertTrue(cap == null || cap >= largest, "the body cap ($cap) holds an append of $largest bytes")
    }

    @Test
    fun aGrantOfExactlyTheCapIsTakenAndServedAsItCame_oneByteMoreIsBadGrant_andNothingIsStored() = testApplication {
        val clock = MutableClock(1_800_000_000_000L)
        val s = TestKit.services(clock = clock)
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val a = Flow.member(c, s, "a@example.com")
        val b = Flow.member(c, s, "b@example.com")
        val x = Flow.member(c, s, "x@example.com")
        val vaultId = uuid()
        val t = clock.now()
        val genesis = c.append(a, vaultId, sign(a, LogEntry.Genesis(vaultId, a.userId, t, a.identity.identityPubB64, "a".repeat(64))), ""","metaBlob":"AAAA","wrappedVk":"AAAA"""")
        assertEquals(200, genesis.status.value, genesis.bodyAsText())
        val head = WireJson.json.decodeFromString(LogAppendResponse.serializer(), genesis.bodyAsText()).head
        s.db.tx { writeConnection(it, a.userId, b.userId, t); writeConnection(it, a.userId, x.userId, t) }

        fun storedGrant(userId: String): String? =
            s.db.read { db -> db.queryOne("SELECT signedGrant FROM grants WHERE vaultId=? AND userId=?", vaultId, userId) { it.getString(1) } }

        // One byte over the cap: refused as the grant's own fault, before anything else about the add; nothing stored.
        val over = grantOf(2_664)
        val addX = sign(a, LogEntry.Add(vaultId, head.seq + 1, head.hash, a.userId, t, x.userId, x.identity.identityPubB64, MemberRole.WRITER, b16()))
        val refused = c.append(a, vaultId, addX, ""","grant":"$over"""")
        assertEquals(400, refused.status.value, refused.bodyAsText())
        assertEquals("bad_grant", refused.errorCode())
        assertNull(storedGrant(x.userId), "nothing stored for the refused add")
        assertEquals(1L, s.db.read { db -> db.queryOne("SELECT COUNT(*) FROM vault_log WHERE vaultId=?", vaultId) { it.getLong(1) } }, "the log holds the genesis only")

        // Exactly the cap: taken.
        val atCap = grantOf(2_663)
        val addB = sign(a, LogEntry.Add(vaultId, head.seq + 1, head.hash, a.userId, t, b.userId, b.identity.identityPubB64, MemberRole.WRITER, b16()))
        val taken = c.append(a, vaultId, addB, ""","grant":"$atCap"""")
        assertEquals(200, taken.status.value, taken.bodyAsText())
        assertEquals(atCap, storedGrant(b.userId), "stored as it came")
        // And served to the member byte for byte.
        val sync = WireJson.json.decodeFromString(SyncResponse.serializer(), c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = b.token).bodyAsText())
        assertEquals(atCap, sync.grants.single { it.vaultId == vaultId }.signedGrant, "served as it came")
    }
}
