package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The editor's save on the iPhone: made only by the press of the editor that stands on that item's page, with that
 * editor's number, in the same opening of the vault; it changes the name alone, every other value read from the item
 * anew; a save not done leaves the editor standing with the engine's reason; and no save runs twice.
 */
class IphoneItemSaveTest {
    /** The fake, counting the saves asked of its content, holding them unanswered while [holding], throwing, or not reading a secret. */
    private class Saving(val fake: FakeAppApi) : AppApi by fake {
        /** Each save asked: the item's id and the vault it was handed. */
        val saves = ArrayList<Pair<String?, String?>>()
        var holding = false
        var throwing = false
        /** The secret fields the content answers nothing for, as a read that fails. */
        val unread = HashSet<SecretField>()
        /** The kinds ("login", "card", "note") whose kept form the content cannot give: it answers null for them. */
        val noKeptForm = HashSet<String>()
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        /** The save held now answers. */
        fun release() {
            val g = assertNotNull(gate, "the bed: a save is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? =
                if (field in unread) null else inner.revealSecret(itemId, field)

            override fun keptLoginForm(itemId: String): LoginInput? = if ("login" in noKeptForm) null else inner.keptLoginForm(itemId)
            override fun keptCardForm(itemId: String): CardInput? = if ("card" in noKeptForm) null else inner.keptCardForm(itemId)
            override fun keptNoteForm(itemId: String): NoteInput? = if ("note" in noKeptForm) null else inner.keptNoteForm(itemId)

            private suspend fun asked(itemId: String?, vaultId: String?) {
                saves += itemId to vaultId
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                if (throwing) throw IllegalStateException("the bed: the engine throws")
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked(itemId, vaultId)
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                asked(itemId, vaultId)
                return inner.saveCard(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                asked(itemId, vaultId)
                return inner.saveNote(itemId, input, vaultId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = Saving(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        var login = ""
        var card = ""
        var note = ""
        var other = ""

        init {
            val f = fake()
            // The one-time secret is seeded in the form the engine stores at a save, so that a save that keeps it keeps it whole.
            login = f.seed(
                v,
                ItemDoc(
                    type = "login", name = "Bank", notes = "k7-login-notes", favorite = true,
                    login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example", "https://login.bank.example"), totp = "otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP"),
                ),
            )
            card = f.seed(
                v,
                ItemDoc(
                    type = "card", name = "Visa", notes = "k7-card-notes", favorite = true,
                    card = CardData(cardholderName = "Rowan K", number = "4111111111111111", expMonth = "07", expYear = "2031", securityCode = "123", postalCode = "94110"),
                ),
            )
            note = f.seed(v, ItemDoc(type = "note", name = "Plans", notes = "k7-note-text", favorite = true))
            other = f.seedLogin(v, "Mail", "rowan-m", "k7-other-word", "https://mail.example")
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)

        fun open(id: String) {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }

        fun lock() {
            press(IphoneVaultRows.LOCK).tap.press(emptyMap())
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** A tap of the Edit press of [item]'s page: the number of the editor it opened. */
        fun edit(item: String): Long {
            press("$EDIT$item").tap.press(emptyMap())
            return assertNotNull(editor(), "the bed: an editor stands").number
        }

        fun savePress(n: Long): IphoneRow.Press = press("$EDIT$n.save")

        /** A tap of the save press of the editor [n] with [name] typed. */
        fun tapSave(n: Long, name: String, p: IphoneRow.Press = savePress(n)) = p.tap.press(p.mayBeEmpty.associateWith { "" } + ("$EDIT$n.name" to name))

        /** The save made as a call, for the page on show now and the editor [n]; its answer kept. */
        fun saveNow(n: Long, name: String, answers: MutableList<ActionResult?>) {
            val page = assertNotNull(m.itemOnShow.value, "the bed: a page on show")
            actions.saveItem(page.itemId, page.opening, n, name, emptyMap()) { answers += it }
        }

        fun back(n: Long): IphoneRow.Back = assertIs(row("$EDIT$n.back"))

        fun leave(n: Long) {
            back(n).tap.press(emptyMap())
            assertNotNull(leaveAsk(n), "the bed: the question").yes.tap.press(emptyMap())
            assertNull(editor(), "the bed: the editor closed")
        }

        fun leaveAsk(n: Long): IphoneRow.Ask? = rows().filter { it.id == "$EDIT$n.leave.ask" }.singleOrNull()?.let { assertIs<IphoneRow.Ask>(it) }

        fun detail(item: String): ItemDetail = assertNotNull(fake().itemDetail(item), "the bed: the item stands")

        /** Every value of [item] but its name and its time, its secrets read back from the engine. */
        fun values(item: String): List<Any?> {
            val d = detail(item)
            return listOf(d.copy(name = "", updatedAt = 0L)) + SecretField.entries.map { it to fake().revealSecret(item, it) }
        }

        fun entries(): List<String> = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.map { it.id }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
    }

    private fun message(r: ActionResult?): String? = when (r) {
        is ActionResult.Failed -> r.message
        is ActionResult.NotDone -> r.message
        else -> null
    }

    // ---- 1. the name alone ----

    /** Attack: a save that drops or blanks a value, keeps one address only, moves the item, or asks the engine twice. */
    @Test
    fun theNameAloneChangesForEachKind() {
        for (kind in listOf("login", "card", "note")) {
            val b = Bed()
            val item = when (kind) {
                "login" -> b.login
                "card" -> b.card
                else -> b.note
            }
            val before = b.values(item)
            val secrets = if (kind == "note") 1 else 3
            assertEquals(secrets, before.drop(1).count { (it as Pair<*, *>).second != null }, "the bed: $kind has its secrets")
            b.open(item)
            val n = b.edit(item)
            b.tapSave(n, "Renamed $kind")
            assertEquals(listOf<Pair<String?, String?>>(item to b.v), b.api.saves, "$kind: the engine asked once, for that item and its own vault")
            assertEquals("Renamed $kind", b.detail(item).name, "$kind: the new name")
            assertEquals(before, b.values(item), "$kind: every other value as it was")
            if (kind == "login") assertEquals(2, b.detail(item).uris.size, "the login keeps both addresses")
            b.crashes.none()
        }
    }

    // ---- 2. kept presses save nothing ----

    /** Attack: a save kept from another editor, item, page or opening, after leaving or a lock, a blank name, or a stopped server or sync. */
    @Test
    fun keptPressesSaveNothing() {
        val b = Bed()
        val before = b.values(b.login)
        b.open(b.login)
        val opening = assertNotNull(b.m.itemOnShow.value).opening
        val n1 = b.edit(b.login)
        val kept = b.savePress(n1)
        b.leave(n1)
        val answers = ArrayList<ActionResult?>()
        b.actions.saveItem(b.login, opening, n1, "After leaving", emptyMap()) { answers += it }
        val n2 = b.edit(b.login)
        assertNotEquals(n1, n2, "the bed: a new number")
        b.tapSave(n1, "Earlier editor", kept)
        b.actions.saveItem(b.login, opening, n1, "Earlier editor", emptyMap()) { answers += it }
        b.actions.saveItem(b.other, opening, n2, "Other item", emptyMap()) { answers += it }
        b.actions.saveItem(b.login, opening, n2, "", emptyMap()) { answers += it }
        b.actions.saveItem(b.login, opening, n2, "   ", emptyMap()) { answers += it }
        b.actions.saveItem(b.login, Any(), n2, "Other opening", emptyMap()) { answers += it }
        assertEquals(n2, b.editor()?.number, "the editor stands")
        b.leave(n2)
        b.actions.closeItem()
        assertNull(b.m.itemOnShow.value, "the bed: the page left")
        b.actions.saveItem(b.login, opening, n2, "Page left", emptyMap()) { answers += it }
        assertTrue(answers.size == 7 && answers.all { it == null }, "nothing launched: $answers")
        assertTrue(b.api.saves.isEmpty(), "the engine is not asked")

        // An earlier opening of the vault, and a lock.
        b.open(b.login)
        val n3 = b.edit(b.login)
        val keptOpening = b.savePress(n3)
        b.lock()
        b.actions.saveItem(b.login, opening, n3, "Locked", emptyMap()) { answers += it }
        b.unlock()
        b.open(b.login)
        val n4 = b.edit(b.login)
        b.tapSave(n3, "Earlier opening", keptOpening)
        b.actions.saveItem(b.login, opening, n4, "Earlier opening", emptyMap()) { answers += it }
        b.actions.saveItem(b.login, opening, n3, "Earlier opening", emptyMap()) { answers += it }
        assertTrue(answers.size == 10 && answers.all { it == null }, "nothing launched: $answers")
        assertTrue(b.api.saves.isEmpty(), "the engine is not asked")
        assertEquals("Bank", b.detail(b.login).name)
        assertEquals(before, b.values(b.login))
        b.crashes.none()

        // The server stops while the editor stands.
        val s = Bed()
        s.open(s.login)
        val sn = s.edit(s.login)
        val sp = s.savePress(sn)
        s.fake().stopServer()
        s.seen()
        assertTrue(assertNotNull(s.m.content.value).state.serverStopped, "the bed: the server stopped")
        s.tapSave(sn, "Stopped", sp)
        val sa = ArrayList<ActionResult?>()
        if (s.m.itemOnShow.value != null) {
            assertFalse(s.savePress(sn).enabled, "stopped server: not enabled")
            s.saveNow(sn, "Stopped", sa)
        }
        assertTrue(sa.all { it == null }, "stopped server: nothing launched")
        assertTrue(s.api.saves.isEmpty(), "stopped server: the engine is not asked")
        assertEquals("Bank", s.detail(s.login).name)

        // The sync stops while the editor stands.
        val h = Bed()
        h.open(h.login)
        val hn = h.edit(h.login)
        val hp = h.savePress(hn)
        h.fake().failNextWith(ItemFailure.Halted)
        h.crashes.scope.launch { h.fake().refresh() }
        h.seen()
        assertEquals(VaultSyncState.STOPPED, assertNotNull(h.m.content.value).state.sync, "the bed: sync stopped")
        h.tapSave(hn, "Halted", hp)
        val ha = ArrayList<ActionResult?>()
        if (h.m.itemOnShow.value != null) h.saveNow(hn, "Halted", ha)
        assertTrue(ha.all { it == null }, "stopped sync: nothing launched")
        assertTrue(h.api.saves.isEmpty(), "stopped sync: the engine is not asked")
        assertEquals("Bank", h.detail(h.login).name)
        h.crashes.none()
    }

    // ---- 3. never twice ----

    /** Attack: a second save while one runs, a way out left enabled while it runs, or no new save after one failed. */
    @Test
    fun neverTwice() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        b.back(n).tap.press(emptyMap())
        assertNotNull(b.leaveAsk(n), "the bed: the question")
        b.api.holding = true
        val kept = b.savePress(n)
        b.tapSave(n, "First", kept)
        assertEquals(1, b.api.saves.size, "asked once")
        val running = b.savePress(n)
        assertTrue(running.busy, "shown busy while it runs")
        assertFalse(b.back(n).enabled, "the back not enabled while it runs")
        val ask = b.leaveAsk(n)
        if (ask != null) {
            assertFalse(ask.yes.enabled, "the leaving yes not enabled while it runs")
            assertFalse(ask.no.enabled, "the leaving no not enabled while it runs")
        }
        b.tapSave(n, "Second", kept)
        b.tapSave(n, "Second", running)
        val second = ArrayList<ActionResult?>()
        b.saveNow(n, "Second", second)
        assertEquals(listOf<ActionResult?>(null), second, "a second save launches nothing")
        assertEquals(1, b.api.saves.size, "a second save asks the engine nothing")

        b.api.holding = false
        b.api.release()
        assertNull(b.editor(), "done: the editor closes")
        assertEquals("First", b.detail(b.login).name)
        assertEquals(1, b.api.saves.size, "asked once in all")
        b.crashes.none()

        // After a save that failed, a new one runs.
        val f = Bed()
        f.open(f.login)
        val fn = f.edit(f.login)
        f.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        f.tapSave(fn, "Failing")
        assertEquals(fn, f.editor()?.number, "the editor stands")
        f.tapSave(fn, "Again")
        assertEquals(2, f.api.saves.size, "a new save runs")
        assertEquals("Again", f.detail(f.login).name)
        assertNull(f.editor())
        f.crashes.none()
    }

    // ---- 4. not done, nothing lost ----

    /** Attack: a failed save drops the editor or its number, swallows the reason, keeps it past the next save, or a throw escapes. */
    @Test
    fun aSaveNotDoneLeavesTheEditorWithTheReason() {
        val b = Bed()
        val before = b.values(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val answers = ArrayList<ActionResult?>()
        b.saveNow(n, "Refused", answers)
        val said = assertNotNull(message(answers.single()), "the bed: a failure with its message")
        assertEquals(n, b.editor()?.number, "the same editor stands")
        val ids = b.ids()
        val at = ids.indexOf("$EDIT$n.said")
        assertTrue(at > 0, "the said line stands")
        assertEquals("$EDIT$n.save", ids[at + 1], "the said line directly before the press")
        assertTrue(ids.indexOf("$EDIT$n.notes") in 1 until at, "the said line after the notes")
        assertEquals("${IphoneItemEditRows.EDITOR}.$n.files.add", ids[at - 1], "the said line after the files, as Android's editor has it")
        val line = assertIs<IphoneRow.Line>(b.row("$EDIT$n.said"))
        assertEquals(IphoneLineLook.ERROR, line.look)
        assertIs<IphoneText.Plain>(line.text, "the engine's words as plain text")
        assertEquals(said, line.text.shown())
        assertEquals("Bank", b.detail(b.login).name, "the item unchanged")
        assertEquals(before, b.values(b.login))

        b.api.holding = true
        b.tapSave(n, "Next")
        assertTrue(b.ids().none { it == "$EDIT$n.said" }, "the next save takes the message away")
        b.api.holding = false
        b.api.release()
        b.crashes.none()

        // The engine throws: the model's line is said, and the editor stands.
        val t = Bed()
        t.open(t.login)
        val tn = t.edit(t.login)
        t.api.throwing = true
        val thrown = ArrayList<ActionResult?>()
        t.saveNow(tn, "Thrown", thrown)
        assertSame(Contained.FAILED, thrown.single(), "the contained failure")
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(t.api, t.m), "the model's line is said")
        assertEquals(tn, t.editor()?.number, "the editor stands")
        assertTrue(t.ids().none { it == "$EDIT$tn.said" }, "no engine's line")
        assertEquals("Bank", t.detail(t.login).name)
        t.crashes.none()
    }

    // ---- 5. a value that cannot be read ----

    /**
     * Attack: a secret that cannot be read saved as the empty text, wiping it. The save reads no secret now: with a
     * secret unreadable, the save still runs and keeps it as stored. Where the content cannot give the item's kept form
     * (the road a kept secret is written back by), nothing is saved.
     */
    @Test
    fun aValueThatCannotBeReadSavesNothing() {
        val secrets = mapOf(
            "login" to listOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET),
            "card" to listOf(SecretField.CARD_NUMBER, SecretField.CARD_CODE, SecretField.NOTES),
            "note" to listOf(SecretField.NOTES),
        )
        for ((kind, fields) in secrets) {
            for (field in fields) {
                // Unreadable: saved, the secret kept as stored, never wiped.
                val b = Bed()
                val item = when (kind) {
                    "login" -> b.login
                    "card" -> b.card
                    else -> b.note
                }
                val before = b.values(item)
                b.open(item)
                val n = b.edit(item)
                b.api.unread += field
                val answers = ArrayList<ActionResult?>()
                b.saveNow(n, "Unread", answers)
                b.api.unread -= field
                assertEquals(listOf<Pair<String?, String?>>(item to b.v), b.api.saves, "$kind $field: the engine asked once")
                assertEquals("Unread", b.detail(item).name, "$kind $field: the name saved")
                assertEquals(before, b.values(item), "$kind $field: every secret kept as stored")
                b.crashes.none()
            }

            // No kept form: nothing launched, the model's line said, the editor stands, the item unchanged.
            val c = Bed()
            val item = when (kind) {
                "login" -> c.login
                "card" -> c.card
                else -> c.note
            }
            val before = c.values(item)
            c.open(item)
            val n = c.edit(item)
            c.api.noKeptForm += kind
            val answers = ArrayList<ActionResult?>()
            c.saveNow(n, "Unread", answers)
            assertEquals(listOf<ActionResult?>(null), answers, "$kind: nothing launched")
            assertTrue(c.api.saves.isEmpty(), "$kind: the engine is not asked")
            assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(c.api, c.m), "$kind: the model's line is said")
            assertEquals(n, c.editor()?.number, "$kind: the editor stands")
            assertEquals(before, c.values(item), "$kind: the item unchanged")
            c.crashes.none()
        }
    }

    // ---- 6. done ----

    /** Attack: a done save leaves the editor, an answer after a lock or after leaving acts, or an offline save counts as not done. */
    @Test
    fun aSaveDoneDrawsThePage() {
        val b = Bed()
        b.open(b.note)
        val n = b.edit(b.note)
        b.tapSave(n, "Renamed")
        assertNull(b.editor(), "the editor closes")
        assertEquals(b.note, b.m.itemOnShow.value?.itemId, "the item's page stays")
        assertEquals("Renamed", assertIs<IphoneRow.Title>(b.row(IphoneItemRows.NAME)).text.shown(), "the page with the new name")
        b.actions.closeItem()
        assertTrue(b.entries().contains(b.note), "the list holds the item")
        assertEquals("Renamed", b.detail(b.note).name)
        b.crashes.none()

        // An answer after the leaving yes.
        val l = Bed()
        l.open(l.login)
        val ln = l.edit(l.login)
        l.api.holding = true
        l.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val late = ArrayList<ActionResult?>()
        l.saveNow(ln, "Late", late)
        l.actions.askLeaveItemEditor(l.login, ln)
        l.actions.leaveItemEditor(l.login, ln)
        val nAfter = l.editor()
        l.api.holding = false
        l.api.release()
        assertNull(l.m.saidOn(l.api.snapshot), "nothing said")
        assertEquals(nAfter?.number, l.editor()?.number, "nothing changes")
        assertTrue(l.ids().none { it.endsWith(".said") }, "no line")
        l.crashes.none()

        // An answer after a lock.
        val k = Bed()
        k.open(k.login)
        val kn = k.edit(k.login)
        k.api.holding = true
        k.saveNow(kn, "Locked", ArrayList())
        k.lock()
        k.api.holding = false
        k.api.release()
        assertNull(k.m.itemOnShow.value, "no page comes back")
        assertNull(k.m.saidOn(k.api.snapshot), "nothing said")
        k.unlock()
        k.open(k.login)
        assertNull(k.editor(), "no editor comes back")
        k.crashes.none()

        // Offline counts as done.
        val o = Bed()
        o.fake().setOffline(true)
        o.seen()
        o.open(o.card)
        val on = o.edit(o.card)
        val answers = ArrayList<ActionResult?>()
        o.saveNow(on, "Offline", answers)
        assertIs<ActionResult.Ok>(answers.single(), "the bed: queued offline")
        assertNull(o.editor(), "offline: the editor closes")
        assertEquals("Offline", o.detail(o.card).name)
        o.crashes.none()
    }

    // ---- 7. ids, scenes, the fault table ----

    /** Attack: an id twice with the new rows, a scene that stops building, or the new call missing from the fault table. */
    @Test
    fun idsScenesAndTheFaultTable() {
        val d = Bed()
        for (id in listOf(d.login, d.card, d.note)) {
            if (d.m.itemOnShow.value != null) d.actions.closeItem()
            d.open(id)
            val n = d.edit(id)
            assertEquals(d.ids().toSet().size, d.ids().size, "$id: no id twice")
            val p = d.savePress(n)
            assertEquals(IphonePressStyle.MAIN, p.style)
            assertEquals(IphonePlaceholder.ITEM_SAVE, assertIs<IphoneText.Ph>(p.label).placeholder)
            assertEquals(listOf("$EDIT$n.name"), p.sends, "the name is sent")
            assertTrue(p.enabled)
            d.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
            d.tapSave(n, "Refused")
            d.back(n).tap.press(emptyMap())
            assertEquals(d.ids().toSet().size, d.ids().size, "$id with the line and the question: no id twice")
            d.leave(n)
        }
        d.crashes.none()

        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            val rows = IphoneScreens(m, c.scope, {}).rows.rows
            assertTrue(rows.isNotEmpty(), "$scene builds")
            c.none()
        }

        assertEquals(1, faultRows.count { it.name == "actions.saveItem" }, "the new call stands in the fault table")
    }
}
