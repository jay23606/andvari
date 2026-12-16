package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A document another writer sealed is data. Whether an item is closed is decided by nothing such a document can carry:
 * a decrypted document that holds the closed form's key, or the web editor's kept key, is an ordinary item. It is
 * closed in the cache like any other, opens whole, and can be edited, copied, moved, given a passkey and restored.
 */
class ForgedClosedMarkTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private val plainJson = Json { encodeDefaults = true }

    private fun login(name: String, pw: String, passkey: PasskeyRecord? = null) = ItemDoc(
        type = "login", name = name, notes = "note-$name",
        login = LoginData(username = "ana", password = pw, uris = listOf("https://example.com"), passkey = passkey),
    )

    /** [doc] sealed under [key] as another writer would seal it, its plaintext carrying [mark] at the top level. */
    private fun forged(r: ItemRig, vaultId: String, key: ByteArray, itemId: String, doc: ItemDoc, mark: String, rev: Long): SyncItem {
        val obj = plainJson.encodeToJsonElement(ItemDoc.serializer(), doc).jsonObject
        val facts = JsonObject(mapOf("pw" to JsonPrimitive(false), "notes" to JsonPrimitive(false), "totp" to JsonPrimitive(false)))
        val plain = JsonObject(obj + (mark to facts)).toString().encodeToByteArray()
        val blob = Envelope.sealB64(r.crypto, key, plain, Ad.item(vaultId, itemId, 1))
        return SyncItem(itemId, vaultId, rev, 0, rev, false, false, 1, emptyList(), blob)
    }

    private fun heldTexts(r: ItemRig): List<String> =
        r.cache.allItems().map { it.doc.toString() } + r.engine.items().map { it.doc.toString() }

    /** The plaintext the last put of [itemId] carries, as text. */
    private fun lastPutText(r: ItemRig, itemId: String, key: ByteArray): String {
        val m = r.server.pushes.flatten().last { it.itemId == itemId && it.item != null }
        val up = assertNotNull(m.item)
        return Envelope.openB64(r.crypto, key, up.blob, Ad.item(m.vaultId, m.itemId, up.formatVersion)).decodeToString()
    }

    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
    }

    @Test
    fun aDecodedDocument_neverCarriesEitherKey_andIsNeverClosed() {
        val r = ItemRig()
        for (mark in RESERVED) {
            val id = r.id()
            val row = forged(r, r.shared, r.sharedKey, id, login("Gate", PW_GATE), mark, 7)
            val doc = r.codec.open(r.sharedKey, row)
            assertFalse(ItemClosed.isClosed(doc), "$mark: a decrypted document is never a closed form")
            assertFalse(mark in doc.extras, "$mark: the key is not kept from the plaintext")
            assertEquals(PW_GATE, doc.login?.password, "$mark: the document is read whole")
        }
    }

    @Test
    fun aClosedForm_isNeverWrittenAsPlaintext() {
        val closed = ItemClosed.close(login("Gate", PW_GATE))
        assertTrue(ItemClosed.isClosed(closed))
        val written = runCatching { plainJson.encodeToString(ItemDoc.serializer(), closed) }
        assertTrue(written.isFailure, "a closed form is refused, not written: ${written.getOrNull()}")
        assertTrue(ItemClosed.isClosed(closed.copy(name = "Gate 2")), "a copy of a closed form stays closed")
    }

    @Test
    fun aPeersItemCarryingEitherKey_isClosedInTheCache_andOpensWhole() = runBlocking<Unit> {
        val r = ItemRig()
        val gate = r.id()
        val yard = r.id()
        r.openShared(items = listOf(
            forged(r, r.shared, r.sharedKey, gate, login("Gate", PW_GATE), ItemClosed.MARK, 7),
            forged(r, r.shared, r.sharedKey, yard, login("Yard", PW_YARD), KEPT, 8),
        ))
        val c = content(r)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(setOf(gate, yard), r.engine.items().map { it.itemId }.toSet(), "both items are listed")
        for ((id, pw) in listOf(gate to PW_GATE, yard to PW_YARD)) {
            val shown = assertNotNull(r.engine.item(id))
            assertTrue(ItemClosed.isClosed(shown.doc), "the working set holds the closed form")
            assertTrue(shown.doc.login?.password.isNullOrEmpty(), "the working set keeps no password")
            assertTrue(shown.doc.notes.isNullOrEmpty(), "the working set keeps no notes")
            assertTrue(ItemClosed.hasPassword(shown.doc), "the closed form says a password is set")
            val whole = assertNotNull(r.engine.open(id), "the item opens")
            assertFalse(ItemClosed.isClosed(whole.doc), "it opens whole")
            assertEquals(pw, whole.doc.login?.password)
            assertEquals(pw, c.revealSecret(id, SecretField.PASSWORD), "its password is shown when asked for")
            for (mark in RESERVED) assertFalse(mark in whole.doc.extras, "$mark is not read from the plaintext")
        }
        for (t in heldTexts(r)) {
            assertFalse(PW_GATE in t, "nothing held keeps the password: $t")
            assertFalse(PW_YARD in t, "nothing held keeps the password: $t")
            assertFalse("note-Gate" in t, "nothing held keeps the notes: $t")
        }
    }

    @Test
    fun aPeersItemCarryingEitherKey_canBeEditedCopiedAndMoved() = runBlocking<Unit> {
        val r = ItemRig()
        val gate = r.id()
        val yard = r.id()
        r.openShared(items = listOf(
            forged(r, r.shared, r.sharedKey, gate, login("Gate", PW_GATE), ItemClosed.MARK, 7),
            forged(r, r.shared, r.sharedKey, yard, login("Yard", PW_YARD), KEPT, 8),
        ))
        val c = content(r)
        assertEquals(ActionResult.Ok, c.syncQuietly())

        assertEquals(ActionResult.Ok, c.saveLogin(gate, LoginInput("Gate 2", "ana", PW_NEW, listOf("https://example.com"), "note-Gate", "", false), null))
        val sent = lastPutText(r, gate, r.sharedKey)
        assertTrue(PW_NEW in sent, "the edit is sent")
        for (mark in RESERVED) assertFalse(mark in sent, "$mark is not written back")
        assertEquals(PW_NEW, r.engine.open(gate)?.doc?.login?.password)

        val before = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.moveOrCopyItem(yard, r.personal, false), "the item is copied")
        val copy = r.server.pushes.drop(before).flatten().single { it.vaultId == r.personal && it.item != null }
        assertEquals(PW_YARD, r.pushedDoc(copy).login?.password, "the copy carries the password")
        assertFalse(KEPT in lastPutText(r, copy.itemId, r.personalKey), "the copy carries no kept key")

        assertEquals(ActionResult.Ok, c.moveOrCopyItem(gate, r.personal, true), "the item is moved")
        val moved = r.engine.items().single { it.vaultId == r.personal && it.doc.name == "Gate 2" }
        assertEquals(PW_NEW, r.engine.open(moved.itemId)?.doc?.login?.password, "the moved item keeps its password")
    }

    @Test
    fun anItemCarryingTheClosedKey_takesAPasskey_andIsRestoredFromTheTrash() = runBlocking<Unit> {
        val r = ItemRig()
        val door = r.id()
        val first = record("Y3JlZC1vbmU", "S0VZLU9ORQ")
        // Another client of the same account sealed it, closed key and all.
        val row = forged(r, r.personal, r.personalKey, door, login("Door", PW_DOOR, first), ItemClosed.MARK, 20)
        r.server.itemRows[door] = row
        r.server.queue.add(r.response(50L, items = listOf(row)))
        assertTrue(r.engine.sync() is ItemResult.Ok)
        val c = content(r)
        assertEquals(ActionResult.Ok, c.syncQuietly())

        val second = record("Y3JlZC10d28", "S0VZLVRXTw")
        assertEquals(ActionResult.Ok, c.savePasskey(second, null, false), "the passkey is saved over the login")
        val after = assertNotNull(r.engine.open(door)).doc
        assertEquals(second.credentialId, after.login?.passkey?.credentialId)
        assertEquals(second.privateKey, after.login?.passkey?.privateKey)
        assertEquals(PW_DOOR, after.login?.password, "the login keeps its password")
        assertFalse(ItemClosed.MARK in lastPutText(r, door, r.personalKey), "the closed key is not written back")

        assertEquals(ActionResult.Ok, c.deleteItem(door))
        assertEquals(ActionResult.Ok, c.openTrash())
        assertEquals(ActionResult.Ok, c.restoreFromTrash(door), "the item is restored")
        assertEquals(PW_DOOR, r.engine.open(door)?.doc?.login?.password, "it comes back whole")
    }

    /**
     * [doc] sealed under [key] with the closed form's facts written out exactly as the closed form holds them, the value
     * that marks a closed form included.
     */
    private fun forgedClosedForm(r: ItemRig, vaultId: String, key: ByteArray, itemId: String, doc: ItemDoc, rev: Long): SyncItem {
        val obj = plainJson.encodeToJsonElement(ItemDoc.serializer(), doc).jsonObject
        val facts = JsonObject(linkedMapOf(
            "closedBy" to JsonPrimitive("andvari"), "notes" to JsonPrimitive(true), "pw" to JsonPrimitive(true), "totp" to JsonPrimitive(false),
        ))
        val plain = JsonObject(obj + (ItemClosed.MARK to facts)).toString().encodeToByteArray()
        val blob = Envelope.sealB64(r.crypto, key, plain, Ad.item(vaultId, itemId, 1))
        return SyncItem(itemId, vaultId, rev, 0, rev, false, false, 1, emptyList(), blob)
    }

    @Test
    fun theClosedFormsExactText_neverMakesAnItemClosed() = runBlocking<Unit> {
        val r = ItemRig()
        val gate = r.id()
        val bare = r.id()
        // One carries its secrets beside the facts; the other is the closed form's own shape, holding none.
        val shape = ItemDoc(type = "login", name = "Bare", login = LoginData(username = "ana", uris = listOf("https://example.com")))
        val gateRow = forgedClosedForm(r, r.shared, r.sharedKey, gate, login("Gate", PW_GATE), 7)
        val bareRow = forgedClosedForm(r, r.shared, r.sharedKey, bare, shape, 8)
        for (row in listOf(gateRow, bareRow)) {
            val doc = r.codec.open(r.sharedKey, row)
            assertFalse(ItemClosed.isClosed(doc), "a decrypted closed form's text is never a closed form")
            assertFalse(ItemClosed.MARK in doc.extras, "its facts are not read from the plaintext")
        }
        r.openShared(items = listOf(gateRow, bareRow))
        val c = content(r)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val shown = assertNotNull(r.engine.item(gate))
        assertTrue(ItemClosed.isClosed(shown.doc), "the working set holds its own closed form")
        assertTrue(shown.doc.login?.password.isNullOrEmpty(), "the working set keeps no password")
        assertTrue(shown.doc.notes.isNullOrEmpty(), "the working set keeps no notes")
        val whole = assertNotNull(r.engine.open(gate), "the item opens")
        assertFalse(ItemClosed.isClosed(whole.doc))
        assertEquals(PW_GATE, whole.doc.login?.password)
        assertEquals(PW_GATE, c.revealSecret(gate, SecretField.PASSWORD))
        val plain = assertNotNull(r.engine.open(bare), "the bare shape opens as an ordinary item")
        assertFalse(ItemClosed.isClosed(plain.doc))
        assertFalse(ItemClosed.hasPassword(plain.doc), "it has no password, whatever its text said")
        for (t in heldTexts(r)) assertFalse(PW_GATE in t, "nothing held keeps the password: $t")
    }

    private fun record(cred: String, keyDer: String) = PasskeyRecord(
        credentialId = cred, rpId = "example.com", rpName = "Example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = keyDer, createdAt = 1_000L,
    )

    private companion object {
        const val KEPT = "andvari.kept"
        val RESERVED = listOf(ItemClosed.MARK, KEPT)
        const val PW_GATE = "pw-g1"
        const val PW_YARD = "pw-y1"
        const val PW_DOOR = "pw-d1"
        const val PW_NEW = "pw-n1"
    }
}
