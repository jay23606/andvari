package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.Strength
import io.silencelen.andvari.core.client.VaultHealth
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertIs

/**
 * The working set keeps every item closed: after an unlock and a full render of the list, what the engine and its cache
 * hold of each item is the closed form ([ItemClosed]), with no password, one-time code key, note, card number, card code,
 * password history, passkey private key, file key or unknown field in it. Showing, copying and filling still give the
 * right value, opened from the sealed item for that one use. Health, reuse and duplicates give the answers the plain
 * passwords give, from keyed hashes whose key ends with the session. Over the real content controller and item engine.
 */
class ClosedInMemoryTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private val plainValues = listOf("pw-Mine", "pw-Mine2", "JBSWY3DPEHPK3PXP", "note-body", "5555555555554444", "456", "90210", "card-holder", "pw-same", "abc")

    private class Rig(val r: ItemRig, val c: EngineVaultContent) {
        fun id(name: String) = c.state.items.single { it.name == name }.itemId
    }

    private fun rig(): Rig = runBlocking {
        val r = ItemRig(keepClosed = true).also { it.openShared() }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        c.syncQuietly()
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Mine", "me", "pw-Mine", listOf("https://mine.test"), "note-body", "JBSWY3DPEHPK3PXP", false), null))
        val s = Rig(r, c)
        // A second password, so the first one goes into the history.
        assertEquals(ActionResult.Ok, c.saveLogin(s.id("Mine"), LoginInput("Mine", "me", "pw-Mine2", listOf("https://mine.test"), "note-body", "JBSWY3DPEHPK3PXP", false), r.personal))
        assertEquals(ActionResult.Ok, c.saveCard(null, CardInput("Our card", "card-holder", "5555555555554444", "08", "32", "456", "90210", "note-body", false), r.shared))
        assertEquals(ActionResult.Ok, c.saveNote(null, NoteInput("Diary", "note-body", false), null))
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Shop A", "me", "pw-same", listOf("https://shop.test"), "", "", false), null))
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Shop B", "me", "pw-same", listOf("https://shop.test"), "", "", false), null))
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Weak", "you", "abc", listOf("https://weak.test"), "", "", false), null))
        s
    }

    private fun assertClosed(doc: ItemDoc, what: String) {
        assertTrue(ItemClosed.isClosed(doc), "$what is in its closed form")
        assertNull(doc.notes, "$what keeps no note")
        doc.login?.let { l ->
            assertNull(l.password, "$what keeps no password")
            assertNull(l.totp, "$what keeps no one-time code key")
            assertTrue(l.passwordHistory.isEmpty(), "$what keeps no password history")
            assertEquals("", l.passkey?.privateKey ?: "", "$what keeps no passkey key")
            assertTrue(l.extras.isEmpty(), "$what keeps no unknown login field")
        }
        doc.card?.let { k ->
            assertNull(k.number, "$what keeps no card number")
            assertNull(k.securityCode, "$what keeps no card code")
            assertNull(k.postalCode, "$what keeps no postal code")
            assertNull(k.cardholderName, "$what keeps no card holder")
            assertNull(k.expMonth, "$what keeps no expiry month")
            assertNull(k.expYear, "$what keeps no expiry year")
        }
        for (a in doc.attachments) assertEquals("", a.fileKey, "$what keeps no file key")
        assertEquals(setOf(ItemClosed.MARK), doc.extras.keys, "$what keeps no unknown field")
        val text = doc.toString()
        for (v in plainValues) assertFalse(text.contains(v), "$what holds nothing of a closed value")
    }

    @Test
    fun afterUnlockAndAFullListRender_theEngineAndItsCacheHoldNoClosedField() = runBlocking<Unit> {
        val s = rig()
        s.r.engine.hydrate()
        s.c.syncQuietly()
        assertEquals(6, s.c.state.items.size, "the list shows every item")
        val held = s.r.cache.allItems()
        assertEquals(6, held.size, "the cache holds every item")
        for (i in held) assertClosed(i.doc, "cache row ${i.doc.name}")
        for (i in s.r.engine.items()) assertClosed(i.doc, "working set row ${i.doc.name}")
    }

    @Test
    fun theListStillShowsWhatItShowedBefore() = runBlocking<Unit> {
        val s = rig()
        val mine = s.c.state.items.single { it.name == "Mine" }
        assertTrue(mine.hasTotp, "a login with a one-time code says so")
        assertEquals("me", mine.username)
        val card = s.c.state.items.single { it.name == "Our card" }
        assertEquals("4444", card.cardLastFour, "a card shows its last four digits")
        assertNotNull(card.cardBrand, "and its brand")
        assertTrue(s.c.fillCards().single { it.itemId == card.itemId }.let { it.hasNumber && it.hasCvv && it.hasExpiry && it.hasName }, "a fill offer says which fields the card holds")
        assertTrue(s.c.fillLogins(listOf("mine.test")).single { it.itemId == mine.itemId }.hasTotp, "a fill offer says the login has a one-time code")
    }

    @Test
    fun showingCopyingAndFilling_giveTheRightValue() = runBlocking<Unit> {
        val s = rig()
        val mine = s.id("Mine")
        val card = s.id("Our card")
        assertEquals("pw-Mine2", s.c.revealSecret(mine, SecretField.PASSWORD))
        assertEquals("note-body", s.c.revealSecret(mine, SecretField.NOTES))
        assertTrue(s.c.revealSecret(mine, SecretField.TOTP_SECRET).orEmpty().endsWith("JBSWY3DPEHPK3PXP"), "the one-time code key opens")
        assertNotNull(s.c.oneTimeCode(mine), "a one-time code is worked out")
        assertEquals("5555555555554444", s.c.revealSecret(card, SecretField.CARD_NUMBER))
        assertEquals("456", s.c.revealSecret(card, SecretField.CARD_CODE))
        assertEquals("pw-Mine2", s.c.fillCredential(mine)?.password, "a fill is given the password")
        assertEquals("5555555555554444", s.c.fillCardField(card, "number"))
        assertEquals("456", s.c.fillCardField(card, "cvv"))
        assertEquals("card-holder", s.c.fillCardField(card, "name"))
        assertEquals("note-body", s.c.revealSecret(s.id("Diary"), SecretField.NOTES))
        for (i in s.r.cache.allItems()) assertClosed(i.doc, "after the uses, cache row ${i.doc.name}")
    }

    @Test
    fun aCopyIntoAnotherVault_carriesEveryClosedField() = runBlocking<Unit> {
        val s = rig()
        assertEquals(ActionResult.Ok, s.c.moveOrCopyItem(s.id("Mine"), s.r.shared, move = false))
        val copy = s.c.state.items.single { it.name == "Mine" && it.vaultId == s.r.shared }.itemId
        assertEquals("pw-Mine2", s.c.revealSecret(copy, SecretField.PASSWORD))
        assertTrue(s.c.revealSecret(copy, SecretField.TOTP_SECRET).orEmpty().endsWith("JBSWY3DPEHPK3PXP"), "the copy's one-time code key opens")
        assertEquals("note-body", s.c.revealSecret(copy, SecretField.NOTES))
    }

    @Test
    fun aClosedDocument_isNeverSealed() = runBlocking<Unit> {
        val s = rig()
        val shown = assertNotNull(s.r.engine.item(s.id("Mine")))
        val put = s.r.engine.sealedPut(s.r.id(), shown.itemId, shown.doc.copy(name = "Renamed"), shown.vaultId, shown.rev, isNew = false)
        assertIs<ItemResult.Failed>(put, "a closed document is refused at the seal")
        assertEquals("pw-Mine2", s.c.revealSecret(shown.itemId, SecretField.PASSWORD), "the item keeps its password")
    }

    @Test
    fun theClosedForm_keepsWhatTheListNeeds_andNothingClosed() {
        val doc = ItemDoc(
            type = "login", name = "Site", notes = "note-body", favorite = true,
            login = LoginData(
                username = "me", password = "pw-Mine", uris = listOf("https://site.test"), totp = "JBSWY3DPEHPK3PXP",
                passwordHistory = listOf(PasswordHistoryEntry("pw-Mine2", 1L)),
                passkey = PasskeyRecord("Y3JlZA", "site.test", "Site", "dXNlcg", "me", "Me", -7, "a2V5LWJ5dGVz", 2L),
                extras = mapOf("hidden" to JsonPrimitive("abc")),
            ),
            card = CardData("card-holder", "5555555555554444", "08", "2032", "456", null, "90210"),
            attachments = listOf(AttachmentRef("f1", "scan.pdf", 10L, "ZmlsZS1rZXk")),
            dupeAck = "sig", extras = mapOf("custom" to JsonPrimitive("90210")),
        )
        val closed = ItemClosed.close(doc)
        assertClosed(closed, "the closed form")
        assertEquals(listOf("Site", "login", "me"), listOf(closed.name, closed.type, closed.login?.username))
        assertEquals(listOf("https://site.test"), closed.login?.uris)
        assertEquals(true, closed.favorite)
        assertEquals("sig", closed.dupeAck)
        assertEquals(listOf("Y3JlZA", "site.test", "dXNlcg", "me"), closed.login?.passkey?.let { listOf(it.credentialId, it.rpId, it.userHandle, it.userName) })
        assertEquals(listOf(Triple("f1", "scan.pdf", 10L)), closed.attachments.map { Triple(it.id, it.name, it.size) })
        assertTrue(ItemClosed.hasTotp(closed) && ItemClosed.hasPassword(closed), "presence is kept as yes or no")
        assertEquals("4444", ItemClosed.cardLastFour(closed))
        assertEquals(ItemClosed.cardLastFour(doc), ItemClosed.cardLastFour(closed))
        assertEquals(ItemClosed.cardBrand(doc), ItemClosed.cardBrand(closed))
        assertEquals(closed, ItemClosed.close(closed), "closing twice changes nothing")
    }

    /** What the plain passwords say: each login's reuse count and strength, as core worked them out before. */
    private fun plainAnswers(s: Rig): Map<String, Pair<Int, Int>> {
        val whole = s.c.state.items.map { assertNotNull(s.r.engine.open(it.itemId), "${it.name} opens") }
        return VaultHealth.healthRows(whole).associate { it.itemId to (it.reused to it.strength) }
    }

    @Test
    fun healthReuseAndDuplicates_giveThePlainPasswordsAnswers_andALockDropsTheKey() = runBlocking<Unit> {
        val s = rig()
        val plain = plainAnswers(s)
        val lines = s.c.itemHealth()
        assertEquals(plain.keys, lines.keys, "the same logins are scored")
        for ((id, a) in plain) {
            assertEquals(a.first, lines.getValue(id).reused, "reuse of $id")
            assertEquals(Strength.label(a.second), lines.getValue(id).strength, "strength of $id")
        }
        assertEquals(1, lines.getValue(s.id("Shop A")).reused)
        assertTrue(lines.getValue(s.id("Weak")).weak)
        s.c.openHealth()
        val view = assertNotNull(s.c.state.health)
        assertEquals(2, view.tiles.reused)
        val cluster = view.duplicates.single()
        assertTrue(cluster.exact, "two copies with one password are exact duplicates")
        assertEquals(setOf(s.id("Shop A"), s.id("Shop B")), cluster.members.map { it.itemId }.toSet())
        assertTrue(s.c.healthKeyHeld, "the keyed hashes have their key while the session is open")
        assertEquals(ActionResult.Ok, s.c.mergeDuplicates(cluster.signature))
        val kept = s.c.state.items.single { it.name.startsWith("Shop") }.itemId
        assertEquals("pw-same", s.c.revealSecret(kept, SecretField.PASSWORD), "a merge keeps the password")
        for (i in s.r.cache.allItems()) assertClosed(i.doc, "after health, cache row ${i.doc.name}")
        s.c.close()
        assertFalse(s.c.healthKeyHeld, "a lock drops the key of the keyed hashes")
    }
}
