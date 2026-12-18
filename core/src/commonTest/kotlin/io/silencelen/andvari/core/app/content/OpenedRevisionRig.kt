package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.silencelen.andvari.core.app.content.OpenedRevisionSeam as S

/**
 * The bed of this set (no placeholder): one account on two devices over one fake server that grades a put as the real
 * server does (spec 03 §5: a put whose base revision is below the stored row's is a conflict; the server keeps the put
 * and hands the displaced row back). [here] is the device whose editor the tests drive; [other] is the account's other
 * device, whose change reaches [here] by a sync. Each is the real item engine under the real content
 * ([EngineVaultContent]), with a durable queue of its own; they share the server, the account's keys and its gate.
 */
internal class OpenedRevisionRig {
    /** [here]'s durable queue and copy, read by [S.queuedBase]. */
    val cache = DurableCache()
    val r = ItemRig(cache)

    /** The device whose editor the tests drive. */
    val here: VaultContent

    /** The account's other device. */
    val other: VaultContent

    init {
        r.server.echo = true
        r.server.journal = true
        here = EngineVaultContent(r.engine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
        // The other device's first sync: a whole answer with the personal vault, as this device's own first one was.
        val otherEngine = ItemEngine(r.server, r.source, r.gate, DurableCache(), r.userId, r.crypto, { r.now })
        r.server.queue.add(
            r.response(r.server.rev, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)),
        )
        kotlinx.coroutines.runBlocking { check(otherEngine.sync() is ItemResult.Ok) { "rig: the other device's first sync" } }
        other = EngineVaultContent(otherEngine, r.crypto, Host(r)).also { it.gate = TestOnlyOpenGate }
    }

    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "ab".repeat(16)
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** The server's revision counter now: every revision a test looks at is at or below it. */
    val top: Long get() = r.server.rev

    /** The revision of [itemId] the server holds now. */
    fun serverRev(itemId: String): Long = assertNotNull(r.server.itemRows[itemId], "rig: the server holds the item").rev

    /** The server answers nothing while [down] (both devices' calls). */
    fun offline(down: Boolean) {
        r.server.offline = down
    }

    // ---- items made here and taken by the other device ----

    suspend fun login(v: S.LoginValues): String {
        assertEquals(ActionResult.Ok, S.addLogin(here, v), "rig: the login is added")
        return landedOnBoth(v.name)
    }

    suspend fun note(v: S.NoteValues): String {
        assertEquals(ActionResult.Ok, S.addNote(here, v), "rig: the note is added")
        return landedOnBoth(v.name)
    }

    suspend fun card(v: S.CardValues): String {
        assertEquals(ActionResult.Ok, S.addCard(here, v), "rig: the card is added")
        return landedOnBoth(v.name)
    }

    /** The id of the item named [name] on this device, once the other device holds it at the server's revision too. */
    private suspend fun landedOnBoth(name: String): String {
        val id = here.state.items.single { it.name == name }.itemId
        assertEquals(ActionResult.Ok, other.refresh(), "rig: the other device syncs")
        assertTrue(other.state.items.any { it.itemId == id }, "rig: the other device holds the item")
        assertTrue(r.server.itemRows[id]?.conflict == false, "rig: the item is not marked as a conflict")
        return id
    }

    // ---- what an editor reads as it opens: each field once, as the apps' editors seed them ----

    fun loginShown(c: VaultContent, itemId: String): S.LoginValues {
        val d = assertNotNull(c.itemDetail(itemId), "rig: the login opens")
        return S.LoginValues(
            d.name, d.username.orEmpty(), c.revealSecret(itemId, SecretField.PASSWORD).orEmpty(), d.uris,
            c.revealSecret(itemId, SecretField.NOTES).orEmpty(), c.revealSecret(itemId, SecretField.TOTP_SECRET).orEmpty(), d.favorite,
        )
    }

    fun noteShown(c: VaultContent, itemId: String): S.NoteValues {
        val d = assertNotNull(c.itemDetail(itemId), "rig: the note opens")
        return S.NoteValues(d.name, c.revealSecret(itemId, SecretField.NOTES).orEmpty(), d.favorite)
    }

    fun cardShown(c: VaultContent, itemId: String): S.CardValues {
        val d = assertNotNull(c.itemDetail(itemId), "rig: the card opens")
        val card = assertNotNull(d.card, "rig: the item is a card")
        return S.CardValues(
            d.name, card.cardholder.orEmpty(), c.revealSecret(itemId, SecretField.CARD_NUMBER).orEmpty(), card.expMonth.orEmpty(),
            card.expYear.orEmpty(), c.revealSecret(itemId, SecretField.CARD_CODE).orEmpty(), card.postalCode.orEmpty(),
            c.revealSecret(itemId, SecretField.NOTES).orEmpty(), d.favorite,
        )
    }

    // ---- the other device's change, made and saved while this device's editor is open ----

    suspend fun otherChangesLogin(itemId: String, change: (S.LoginValues) -> S.LoginValues) {
        val before = serverRev(itemId)
        val o = S.openEditor(other, itemId)
        assertEquals(ActionResult.Ok, S.saveLogin(other, o, change(loginShown(other, itemId))), "rig: the other device's change is saved")
        assertTrue(serverRev(itemId) > before, "rig: the server took the other device's change")
    }

    suspend fun otherChangesNote(itemId: String, change: (S.NoteValues) -> S.NoteValues) {
        val before = serverRev(itemId)
        val o = S.openEditor(other, itemId)
        assertEquals(ActionResult.Ok, S.saveNote(other, o, change(noteShown(other, itemId))), "rig: the other device's change is saved")
        assertTrue(serverRev(itemId) > before, "rig: the server took the other device's change")
    }

    suspend fun otherChangesCard(itemId: String, change: (S.CardValues) -> S.CardValues) {
        val before = serverRev(itemId)
        val o = S.openEditor(other, itemId)
        assertEquals(ActionResult.Ok, S.saveCard(other, o, change(cardShown(other, itemId))), "rig: the other device's change is saved")
        assertTrue(serverRev(itemId) > before, "rig: the server took the other device's change")
    }

    /** This device syncs, and so holds the other device's change (the event bell's sync, in the apps). */
    suspend fun syncHere() {
        assertEquals(ActionResult.Ok, here.refresh(), "rig: this device syncs")
    }

    /** Both devices sync twice, so every copy, mark and clearing put has gone round. */
    suspend fun settle() {
        repeat(2) {
            assertEquals(ActionResult.Ok, here.refresh(), "rig: this device syncs")
            assertEquals(ActionResult.Ok, other.refresh(), "rig: the other device syncs")
        }
    }

    // ---- what the person can see ----

    /** One version of an item as a device shows it. */
    data class Version(
        val itemId: String,
        val name: String,
        val username: String?,
        val password: String?,
        val notes: String?,
        val cardNumber: String?,
        val postalCode: String?,
    )

    fun version(c: VaultContent, itemId: String): Version? {
        val d = c.itemDetail(itemId) ?: return null
        return Version(
            itemId, d.name, d.username, c.revealSecret(itemId, SecretField.PASSWORD), c.revealSecret(itemId, SecretField.NOTES),
            c.revealSecret(itemId, SecretField.CARD_NUMBER), d.card?.postalCode,
        )
    }

    /** Every version of [itemId] the person can see on [c]: the item, then each conflict copy of it ([S.copiesOf]). */
    fun seen(c: VaultContent, itemId: String): List<Version> =
        listOfNotNull(version(c, itemId)) + S.copiesOf(c, r.crypto, itemId, top).mapNotNull { version(c, it) }

    /**
     * After a save over a change made meanwhile, and [settle]: on this device and then on the other one, the version that
     * holds the other device's change ([isTheirs], said as [theirs]) and the one that holds this device's edit ([isMine],
     * said as [mine]) are both among what the person can see (the item, or a conflict copy of it); one copy at most; and
     * this device tells the person ([S.told]).
     */
    fun assertNeitherLost(itemId: String, theirs: String, isTheirs: (Version) -> Boolean, mine: String, isMine: (Version) -> Boolean) {
        for ((who, c) in listOf("this device" to here, "the other device" to other)) {
            val seen = seen(c, itemId)
            assertTrue(seen.any(isTheirs), "$who: $theirs is lost (neither the item's nor in a copy it lists): $seen")
            assertTrue(seen.any(isMine), "$who: $mine is lost (neither the item's nor in a copy it lists): $seen")
            assertTrue(S.copiesOf(c, r.crypto, itemId, top).size <= 1, "$who: one copy at most: $seen")
        }
        assertTrue(S.told(here, r.crypto, itemId, top), "this device tells the person, the way a conflict copy is told")
    }

    /** After a save with no change made meanwhile, and [settle]: on both devices the item alone, holding [isMine]; nothing told. */
    fun assertPlainSave(itemId: String, mine: String, isMine: (Version) -> Boolean) {
        for ((who, c) in listOf("this device" to here, "the other device" to other)) {
            val seen = seen(c, itemId)
            assertEquals(1, seen.size, "$who: the item alone, no copy: $seen")
            assertTrue(isMine(seen.single()), "$who: the item holds $mine: $seen")
        }
        assertFalse(S.told(here, r.crypto, itemId, top), "nothing is told")
        assertEquals(1, r.server.itemRows.values.count { !it.deleted }, "one item at the server")
    }
}
