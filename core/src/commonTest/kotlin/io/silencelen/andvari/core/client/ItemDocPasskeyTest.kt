package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.SharedGrant
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The passkey record of a login (spec 02 §3.3): its typed field on [LoginData], the keeping of
 * unknown keys inside it, and a value that is no record, which is kept unread and never makes an
 * item or a backup fail. Consumes
 * spec/test-vectors/itemdoc-passkey.json.
 */
class ItemDocPasskeyTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("itemdoc-passkey.json")).jsonObject

    /** Mirrors Account's private json config. */
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val items: Map<String, JsonObject> by lazy {
        val all = v.getValue("items").jsonArray.map { it.jsonObject }
        assertTrue(all.size in 1..100, "vector item count out of bounds: ${all.size}")
        all.associateBy { it.getValue("name").jsonPrimitive.content }
    }

    private fun docText(name: String): String = items.getValue(name).getValue("docJson").jsonPrimitive.content
    private fun documentText(): String = v.getValue("document").jsonObject.getValue("docJson").jsonPrimitive.content
    private fun problemOf(name: String): String? = ItemDocShape.problem(Json.parseToJsonElement(docText(name)))
    private fun decode(text: String): ItemDoc = json.decodeFromString(ItemDoc.serializer(), text)
    private fun encode(doc: ItemDoc): String = json.encodeToString(ItemDoc.serializer(), doc)
    private fun obj(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun assertValid(names: List<String>) {
        for (n in names) assertNull(problemOf(n), "$n must pass the check")
    }

    /** The vector cases whose `login.passkey` is present, not null and not a well-typed record. */
    private val illTyped = listOf(
        "passkey-string", "passkey-number", "passkey-array", "passkey-boolean",
        "missing-credentialId", "missing-rpId", "missing-userHandle", "missing-userName",
        "missing-alg", "missing-privateKey", "missing-createdAt",
        "credentialId-number", "alg-string", "createdAt-string", "rpId-null",
        "rpName-number", "userDisplayName-object", "createdAt-beyond-2^53",
    )

    private fun loginText(passkey: String): String =
        "{\"type\":\"login\",\"name\":\"Example\",\"login\":{\"username\":\"sam\",\"passkey\":$passkey}}"

    /** The well-typed record of the whole document with one key replaced by [value] (raw JSON) or removed. */
    private fun recordWith(key: String, value: String?): String {
        val base = obj(documentText()).getValue("login").jsonObject.getValue("passkey").jsonObject
        val out = if (value == null) JsonObject(base - key) else JsonObject(base + (key to Json.parseToJsonElement(value)))
        return out.toString()
    }

    /** Decoding gives no typed passkey and keeps the value; an edit and an encode write it back unchanged. */
    private fun assertKeptNotRead(label: String, text: String) {
        val raw = obj(text).getValue("login").jsonObject.getValue("passkey")
        val doc = decode(text)
        val login = assertNotNull(doc.login, label)
        assertNull(login.passkey, "$label: no typed passkey")
        val out = obj(encode(doc.copy(login = login.copy(username = "sam@example.org")))).getValue("login").jsonObject
        assertEquals("sam@example.org", out.getValue("username").jsonPrimitive.content, label)
        assertEquals(raw, out["passkey"], "$label: the value is written back as it was read")
        assertEquals(raw, decode(encode(doc)).login?.extras?.get("passkey"), "$label: kept again after a round trip")
    }

    @Test
    fun everyItem_reachesItsVectorVerdict() {
        for ((name, case) in items) {
            val problem = ItemDocShape.problem(Json.parseToJsonElement(case.getValue("docJson").jsonPrimitive.content))
            assertEquals(case.getValue("valid").jsonPrimitive.boolean, problem == null, "$name: $problem")
        }
        assertNull(ItemDocShape.problem(Json.parseToJsonElement(documentText())), "the whole document")
    }

    @Test
    fun everyItem_readsATypedPasskeyExactlyWhenItsVectorSaysSo() {
        for ((name, case) in items) {
            val doc = decode(case.getValue("docJson").jsonPrimitive.content)
            assertEquals(case.getValue("passkey").jsonPrimitive.boolean, doc.login?.passkey != null, name)
        }
        assertTrue(v.getValue("document").jsonObject.getValue("passkey").jsonPrimitive.boolean)
        assertNotNull(decode(documentText()).login?.passkey)
    }

    @Test
    fun hostile1_illTypedPasskey_isValid_notRead_andKeptThroughAnEdit() {
        for (n in illTyped) {
            assertNull(problemOf(n), "$n must pass the check")
            assertFalse(items.getValue(n).getValue("passkey").jsonPrimitive.boolean, n)
            assertKeptNotRead(n, docText(n))
        }
        assertValid(listOf("passkey-null"))
    }

    @Test
    fun hostile2_aBackupWithOneIllTypedPasskey_stillDecodes_withEveryItem() {
        val first = "{\"itemId\":\"i1\",\"vaultId\":\"v\",\"formatVersion\":1,\"updatedAt\":0," +
            "\"doc\":{\"type\":\"login\",\"name\":\"First\",\"login\":{\"username\":\"a\"}}}"
        val second = "{\"itemId\":\"i2\",\"vaultId\":\"v\",\"formatVersion\":1,\"updatedAt\":0,\"doc\":${loginText("7")}}"
        val payload = "{\"v\":1,\"exportedAt\":1,\"vaults\":[{\"vaultId\":\"v\",\"type\":\"personal\",\"name\":\"P\",\"role\":\"owner\"}]," +
            "\"items\":[$first,$second]}"
        val p = json.decodeFromString(BackupPayload.serializer(), payload)
        assertEquals(listOf("i1", "i2"), p.items.map { it.itemId })
        assertEquals("a", p.items[0].doc.login?.username)
        val login = assertNotNull(p.items[1].doc.login)
        assertEquals("sam", login.username)
        assertNull(login.passkey)
        assertEquals(Json.parseToJsonElement("7"), login.extras["passkey"])
        val again = obj(json.encodeToString(BackupItem.serializer(), p.items[1])).getValue("doc").jsonObject
        assertEquals(Json.parseToJsonElement("7"), again.getValue("login").jsonObject["passkey"])
    }

    @Test
    fun hostile3_theDecoderAlone_neverThrows_andKeepsEveryIllTypedValue() {
        val deep = StringBuilder()
        repeat(300) { deep.append("{\"a\":") }
        deep.append("1")
        repeat(300) { deep.append("}") }
        val values = listOf(
            "\"X1yz3kOC7zdKePj0iIWgVA\"", "7", "[1,2]", "{}", deep.toString(),
            recordWith("alg", "1.5"), recordWith("alg", "\"-7\""), recordWith("createdAt", "9007199254740992"),
            recordWith("credentialId", "1234"), recordWith("privateKey", "null"),
        )
        for ((i, value) in values.withIndex()) {
            val text = loginText(value)
            val doc = runCatching { decode(text) }
            assertTrue(doc.isSuccess, "value $i: ${doc.exceptionOrNull()?.let { it::class.simpleName }}")
            assertKeptNotRead("value $i", text)
        }
    }

    @Test
    fun hostile4_aTypedPasskeySetOverAKeptValue_isWrittenOnce_andWins() {
        val pk = assertNotNull(decode(documentText()).login?.passkey)
        val kept = decode(docText("passkey-number"))
        val doc = kept.copy(login = kept.login!!.copy(passkey = pk))
        val text = encode(doc)
        assertEquals(1, Regex("\"passkey\"").findAll(text).count(), text)
        assertEquals(pk, decode(text).login?.passkey)
        assertNull(decode(text).login?.extras?.get("passkey"))
    }

    @Test
    fun hostile5_aRemovedPasskey_isNotWrittenBack() {
        val doc = decode(documentText())
        val out = obj(encode(doc.copy(login = doc.login!!.copy(passkey = null)))).getValue("login").jsonObject
        assertFalse("passkey" in out, "a removed passkey is never written: $out")
        assertEquals(obj(documentText()).getValue("login").jsonObject["x-login"], out["x-login"])
        val wellTyped = obj(documentText()).getValue("login").jsonObject.getValue("passkey")
        val stale = LoginData(username = "sam", extras = mapOf("passkey" to wellTyped))
        val staleOut = obj(json.encodeToString(LoginData.serializer(), stale))
        assertFalse("passkey" in staleOut, "a well-typed record among the unknown keys is never written: $staleOut")
    }

    @Test
    fun hostile6_aLoginWithoutPasskey_writesTheSameText_andNoKnownKeyIsShadowed() {
        val sample = LoginData(username = "sam", uris = listOf("https://example.com/"))
        val plain = json.encodeToString(LoginData.serializer(), sample)
        assertEquals(json.encodeToString(LoginData.generatedSerializer(), sample), plain)
        assertFalse("passkey" in plain, plain)
        val stale = LoginData(username = "sam", extras = mapOf("username" to Json.parseToJsonElement("\"old\""), "x-l" to Json.parseToJsonElement("1")))
        val out = json.encodeToString(LoginData.serializer(), stale)
        assertEquals(1, Regex("\"username\"").findAll(out).count(), out)
        assertEquals("sam", obj(out).getValue("username").jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement("1"), obj(out)["x-l"])
        val nullName = obj(json.encodeToString(LoginData.serializer(), stale.copy(username = null)))
        assertEquals(Json.parseToJsonElement("null"), nullName["username"])
    }

    @Test
    fun hostile7_theRecordsText_namesItsUnknownKeys_butNotTheirValues() {
        val pk = assertNotNull(decode(documentText()).login?.passkey)
        val long = "Zq".repeat(300)
        val text = pk.copy(extras = mapOf("x-note" to Json.parseToJsonElement("\"$long\""))).toString()
        assertTrue("x-note" in text, text)
        assertFalse(long in text, "an unknown key's value is never printed")
        assertFalse("Zq" in text, "an unknown key's value is never printed")
    }

    @Test
    fun case5_valuesAreNotJudged() {
        assertValid(
            listOf(
                "alg-unknown", "credentialId-short", "privateKey-unparseable",
                "optional-keys-null", "optional-keys-absent", "unknown-key-in-passkey",
            ),
        )
    }

    @Test
    fun case6_emptyPassword_verdictIsTheSameWithAndWithoutPasskey() {
        assertValid(listOf("empty-password-without-passkey", "empty-password-with-passkey"))
    }

    @Test
    fun case7_topLevelPasskeyOfNoteOrCard_isAnUnknownKeyKeptOnRewrite() {
        for (n in listOf("note-with-top-level-passkey", "card-with-top-level-passkey", "note-with-top-level-passkey-string")) {
            assertNull(problemOf(n), n)
            val raw = obj(docText(n))
            val doc = decode(docText(n))
            assertNull(doc.login, n)
            assertEquals(raw.getValue("passkey"), doc.extras["passkey"], n)
            val out = obj(encode(doc.copy(name = "Renamed")))
            assertEquals(raw.getValue("passkey"), out["passkey"], n)
            assertEquals(null, out["login"]?.let { it as? JsonObject }, n)
        }
    }

    @Test
    fun case1_unknownKeyInsidePasskey_survivesAnEditOfTheUserName_asJson() {
        val raw = obj(documentText())
        val doc = decode(documentText())
        val edited = doc.copy(login = doc.login!!.copy(username = "sam@example.org"))
        val out = obj(encode(edited))
        val outLogin = out.getValue("login").jsonObject
        assertEquals("sam@example.org", outLogin.getValue("username").jsonPrimitive.content)
        assertEquals(raw.getValue("login").jsonObject.getValue("passkey"), outLogin.getValue("passkey"))
        assertEquals(raw.getValue("login").jsonObject["x-login"], outLogin["x-login"])
    }

    @Test
    fun case1_typedRecord_roundTrips_andKeepsItsUnknownKeyThroughACopyEdit() {
        val rawPasskey = obj(documentText()).getValue("login").jsonObject.getValue("passkey").jsonObject
        val doc = decode(documentText())
        val pk = assertNotNull(doc.login?.passkey)
        assertEquals("X1yz3kOC7zdKePj0iIWgVA", pk.credentialId)
        assertEquals("example.com", pk.rpId)
        assertEquals("Example", pk.rpName)
        assertEquals("UsDL98hOkjE", pk.userHandle)
        assertEquals("sam@example.com", pk.userName)
        assertEquals("Sam Example", pk.userDisplayName)
        assertEquals(-7L, pk.alg)
        assertEquals(rawPasskey.getValue("privateKey").jsonPrimitive.content, pk.privateKey)
        assertEquals(1764979200000L, pk.createdAt)
        assertEquals(rawPasskey.getValue("x-passkey"), pk.extras["x-passkey"])
        assertEquals(setOf("x-passkey"), pk.extras.keys)

        assertEquals(doc, decode(encode(doc)))

        val edited = doc.copy(login = doc.login!!.copy(username = "sam@example.org"))
        assertEquals(pk, edited.login?.passkey)
        val again = decode(encode(edited))
        assertEquals("sam@example.org", again.login?.username)
        assertEquals(pk, again.login?.passkey)
        assertEquals(rawPasskey.getValue("x-passkey"), again.login?.passkey?.extras?.get("x-passkey"))
    }

    @Test
    fun case2_typedPasskeyWins_overAStaleCopyAmongTheLoginsUnknownKeys() {
        val pk = assertNotNull(decode(docText("privateKey-unparseable")).login?.passkey)
        val stale = obj(docText("alg-unknown")).getValue("login").jsonObject.getValue("passkey")
        val doc = ItemDoc(
            type = "login",
            name = "Example",
            login = LoginData(username = "sam", passkey = pk, extras = mapOf("passkey" to stale, "x-l" to Json.parseToJsonElement("1"))),
        )
        val text = encode(doc)
        assertEquals(1, Regex("\"passkey\"").findAll(text).count(), text)
        val back = decode(text)
        assertEquals(pk, back.login?.passkey)
        assertEquals(-7L, back.login?.passkey?.alg)
        assertEquals(Json.parseToJsonElement("1"), back.login?.extras?.get("x-l"))
    }

    @Test
    fun case3_nullPasskey_readsAsNoPasskey_andALoginWithoutOneWritesNoKey() {
        val doc = decode(docText("passkey-null"))
        assertNull(doc.login?.passkey)
        assertEquals("sam", doc.login?.username)
        val out = obj(encode(doc)).getValue("login").jsonObject
        assertFalse("passkey" in out, "an absent passkey is never written: $out")
        val plain = obj(encode(ItemDoc(type = "login", name = "Example", login = LoginData(username = "sam")))).getValue("login").jsonObject
        assertFalse("passkey" in plain, "a login without a passkey writes no passkey key: $plain")
    }

    @Test
    fun case5_unjudgedValues_areHeldAsWritten() {
        assertEquals(-8L, decode(docText("alg-unknown")).login?.passkey?.alg)
        assertEquals("abc", decode(docText("credentialId-short")).login?.passkey?.credentialId)
        assertEquals("AA", decode(docText("privateKey-unparseable")).login?.passkey?.privateKey)
        val noOptionals = assertNotNull(decode(docText("optional-keys-null")).login?.passkey)
        assertNull(noOptionals.rpName)
        assertNull(noOptionals.userDisplayName)
    }

    @Test
    fun case6_emptyPasswordWithPasskey_holdsBoth() {
        val login = assertNotNull(decode(docText("empty-password-with-passkey")).login)
        assertEquals("", login.password)
        assertNotNull(login.passkey)
        assertEquals("", decode(docText("empty-password-without-passkey")).login?.password)
    }

    @Test
    fun case7_noTypedPasskey_isReadFromANoteOrACard() {
        for (n in listOf("note-with-top-level-passkey", "card-with-top-level-passkey", "note-with-top-level-passkey-string")) {
            val doc = decode(docText(n))
            assertNull(doc.login?.passkey, n)
            assertTrue("passkey" in doc.extras, n)
        }
    }

    @Test
    fun theRecordsText_neverHoldsThePrivateKey() {
        val pk = assertNotNull(decode(documentText()).login?.passkey)
        assertFalse(pk.privateKey in pk.toString())
        assertFalse(pk.privateKey in decode(documentText()).toString())
    }

    /** The decrypt boundary itself: every failing item, sealed under a real vault key, is refused
     *  by [Account.decryptItem] and every passing one opens. */
    @Test
    fun decryptItem_refusesEveryInvalidItem_andOpensEveryValidOne() {
        val member = enrolledAccount()
        val vaultId = "77777777-7777-4777-8777-777777777777"
        val vk = crypto.randomBytes(32)
        member.addGrant(WireGrant(vaultId, member.userId, "writer", wrappedVk = Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(vaultId, member.userId)), rev = 1, sealedVk = null))
        val texts: List<Pair<JsonElement, String>> =
            items.values.map { it.getValue("valid") to it.getValue("docJson").jsonPrimitive.content }
        for ((valid, text) in texts) {
            val itemId = member.newItemId()
            val blob = Envelope.sealB64(crypto, vk, text.encodeToByteArray(), Ad.item(vaultId, itemId, 1))
            val w = WireItem(itemId, vaultId, 1, 0, 0, false, false, 1, emptyList(), blob)
            if (valid.jsonPrimitive.boolean) member.decryptItem(w) else assertFailsWith<MalformedItemException>(text) { member.decryptItem(w) }
        }
    }

    private fun enrolledAccount(): Account {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val masterWord = "passkey shape test"
        val invite = "passkey-test"
        val (_, account) = Account.enroll(
            inviteToken = invite,
            email = "passkey@example.com",
            displayName = "Passkey",
            password = masterWord,
            params = KdfParams(ops = 1, memBytes = 8 * 1024 * 1024),
            recoveryPublicKey = recovery.publicKey,
            recoveryFingerprint = Escrow.fingerprint(crypto, recovery.publicKey),
            deviceName = "passkey-device",
            crypto = crypto,
        )
        return account
    }
}
