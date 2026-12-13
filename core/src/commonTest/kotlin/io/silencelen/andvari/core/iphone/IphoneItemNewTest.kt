package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Adding an item on the iPhone: the Add press on the vault's plain list, the choice of the kind in its place, and the
 * new item's editor in place of the list, with its title, the choice of the vault, the name and the Save. A shared vault
 * is handed to the engine only where the person chose it, and a new item is saved once.
 */
class IphoneItemNewTest {
    /** One save asked of the content: its kind, the item's id and the vault handed, and what it was given. */
    private class Asked(val kind: String, val itemId: String?, val vaultId: String?, val login: LoginInput?, val card: CardInput?, val note: NoteInput?)

    /** The fake, counting the saves asked of its content, holding them unanswered while [holding], offering [offered] where set. */
    private class Adding(val fake: FakeAppApi) : AppApi by fake {
        val saves = ArrayList<Asked>()
        var holding = false

        /** A held save is held after the engine saved it, its answer only coming late. */
        var late = false

        /** The vaults offered for a new item in place of the fake's own; null for the fake's. */
        var offered: List<VaultChoiceView>? = null
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            val g = assertNotNull(gate, "the bed: a save is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun vaultsForNewItems(): List<VaultChoiceView> = offered ?: inner.vaultsForNewItems()

            private suspend fun asked(a: Asked) {
                saves += a
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
            }

            /** [a] asked: held before the engine's save, or with [late] after it, so that its answer comes late. */
            private suspend fun answered(a: Asked, save: suspend () -> ActionResult): ActionResult {
                if (!late) {
                    asked(a)
                    return save()
                }
                val r = save()
                asked(a)
                return r
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult =
                answered(Asked("login", itemId, vaultId, input, null, null)) { inner.saveLogin(itemId, input, vaultId) }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult =
                answered(Asked("card", itemId, vaultId, null, input, null)) { inner.saveCard(itemId, input, vaultId) }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult =
                answered(Asked("note", itemId, vaultId, null, null, input)) { inner.saveNote(itemId, input, vaultId) }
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
        val api = Adding(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        /** Every change the screens told, in order. */
        val parts = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        val item: String

        init {
            item = fake().seedNote(v, "Plans", "k9-note-text")
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())

        /** The Add press, then the kind's press: the number of the editor it opened. */
        fun add(kind: String): Long {
            tap(ADD)
            tap("$ADD.$kind")
            return assertNotNull(m.addingItem, "the bed: a new item's editor stands").number
        }

        /** The Save of the editor [n] with [name] typed and every other field left empty. */
        fun save(n: Long, name: String) {
            val save = press("$NEW$n.save")
            save.tap.press(save.mayBeEmpty.associateWith { "" } + ("$NEW$n.name" to name))
        }

        fun lock() {
            tap(IphoneVaultRows.LOCK)
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        /** Two shared vaults this account can write, beside the personal one. */
        fun shared() {
            fake().addSharedVault(S1, "Team", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
            fake().addSharedVault(S2, "Family", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
            seen()
        }

        fun offered(): List<VaultChoiceView> = assertNotNull(m.content.value).vaultsForNewItems()
    }

    private companion object {
        const val ADD = "vault.add"
        const val NEW = "vault.item.new."
        const val S1 = "shared-k9-1"
        const val S2 = "shared-k9-2"
        val KINDS = listOf("login", "card", "note")
        val KIND_WORDS = mapOf("login" to IphonePlaceholder.KIND_LOGIN, "card" to IphonePlaceholder.KIND_CARD, "note" to IphonePlaceholder.KIND_NOTE)

        fun message(r: ActionResult?): String? = when (r) {
            is ActionResult.Failed -> r.message
            is ActionResult.NotDone -> r.message
            else -> null
        }
    }

    // ---- 1. the list ----

    /** Attack: the press out of place, drawn on a page or under a stopped server or sync, the kinds not in its place, the ask kept. */
    @Test
    fun theAddPressAndTheKinds() {
        val b = Bed()
        val ids = b.ids()
        assertEquals(ADD, ids[ids.indexOf(IphoneVaultRows.SEARCH) + 3], "directly after the search, its sort and its kind")
        assertEquals(IphonePlaceholder.ITEM_ADD, assertIs<IphoneText.Ph>(b.press(ADD).label).placeholder)
        assertFalse(b.m.addKindsAsked)
        b.tap(ADD)
        assertTrue(b.m.addKindsAsked, "the model holds the ask")
        val asked = b.ids()
        val at = asked.indexOf(IphoneVaultRows.SEARCH)
        assertEquals(KINDS.map { "$ADD.$it" } + "$ADD.cancel", asked.subList(at + 3, at + 7), "the kinds in its place")
        assertFalse(ADD in asked, "the press is gone")
        for (kind in KINDS) assertEquals(KIND_WORDS.getValue(kind), assertIs<IphoneText.Ph>(b.press("$ADD.$kind").label).placeholder, kind)
        val cancel = b.press("$ADD.cancel")
        assertEquals(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(cancel.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, cancel.style)
        b.tap("$ADD.cancel")
        assertFalse(b.m.addKindsAsked)
        assertEquals(ADD, b.ids()[b.ids().indexOf(IphoneVaultRows.SEARCH) + 3], "cancel puts it back")

        // An item's page: no Add; the ask goes when it opens.
        b.tap(ADD)
        assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.single { it.id == b.item }.tap.press(emptyMap())
        assertEquals(b.item, b.m.itemOnShow.value?.itemId)
        assertTrue(b.ids().none { it == ADD || it.startsWith("$ADD.") }, "not on an item's page")
        b.actions.askAddKinds()
        assertFalse(b.m.addKindsAsked, "no ask on an item's page")
        b.actions.closeItem()
        assertFalse(b.m.addKindsAsked, "gone after the page")
        assertTrue(ADD in b.ids())

        // A lock takes the ask away.
        b.tap(ADD)
        b.lock()
        b.unlock()
        assertFalse(b.m.addKindsAsked, "gone after a lock")
        assertTrue(ADD in b.ids())

        // A stopped server, a stopped sync: not drawn, and the model asks nothing.
        val s = Bed()
        s.fake().stopServer()
        s.seen()
        assertTrue(assertNotNull(s.m.content.value).state.serverStopped, "the bed: the server stopped")
        assertTrue(s.ids().none { it == ADD || it.startsWith("$ADD.") }, "stopped server: no Add")
        s.actions.askAddKinds()
        assertFalse(s.m.addKindsAsked)
        val h = Bed()
        h.fake().failNextWith(ItemFailure.Halted)
        h.crashes.scope.launch { h.fake().refresh() }
        h.seen()
        assertEquals(VaultSyncState.STOPPED, assertNotNull(h.m.content.value).state.sync, "the bed: sync stopped")
        assertTrue(h.ids().none { it == ADD || it.startsWith("$ADD.") }, "stopped sync: no Add")
        h.actions.askAddKinds()
        h.actions.openAddingItem("login")
        assertNull(h.m.addingItem, "stopped sync: no editor")
        b.crashes.none()
        s.crashes.none()
        h.crashes.none()
    }

    // ---- 2. the editor ----

    /** Attack: the list drawn under the editor, a wrong title, a start on the name, a number reused, a kept press acting in a later editor. */
    @Test
    fun aKindOpensTheEditorInPlaceOfTheList() {
        val b = Bed()
        // The existing editor's counter is the same one.
        assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.single { it.id == b.item }.tap.press(emptyMap())
        b.tap("${IphoneItemEditRows.ROOT}.${b.item}")
        val e = assertNotNull(b.m.itemOnShow.value?.editor).number
        b.actions.askLeaveItemEditor(b.item, e)
        b.actions.leaveItemEditor(b.item, e)
        b.actions.closeItem()
        val numbers = ArrayList<Long>()
        numbers += e
        val above = b.ids().takeWhile { it != IphoneVaultRows.SEARCH }.filter { it != IphoneVaultRows.SYNC }
        for (kind in KINDS) {
            val n = b.add(kind)
            assertTrue(numbers.none { it >= n }, "$kind: a new number")
            numbers += n
            val ids = b.ids()
            val id = "$NEW$n"
            val fields = when (kind) {
                // A login's Generate press stands directly under its password.
                "login" -> listOf("username", "password", "generate", "address", "totp")
                "card" -> listOf("cardholder", "cardNumber", "expMonth", "expYear", "cardCode", "postalCode")
                else -> emptyList()
            } + "notes"
            assertEquals(listOf("$id.back", "$id.title", "$id.name") + fields.map { "$id.$it" } + listOf("$id.save"), ids.filter { it.startsWith("$id.") }, "$kind: the editor's rows")
            assertEquals(IphoneVaultRows.LOCK, ids[ids.indexOf("$id.save") + 1], "$kind: the lock after the editor")
            assertEquals(above, ids.takeWhile { it != "$id.back" }, "$kind: the lines above stay")
            for (gone in listOf(IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneVaultRows.EMPTY, ADD, IphoneVaultRows.MORE)) assertFalse(gone in ids, "$kind: no $gone")
            assertTrue(ids.none { it.startsWith("$ADD.") }, "$kind: no kinds")
            val title = assertIs<IphoneText.Ph>(assertIs<IphoneRow.Title>(b.row("$id.title")).text)
            assertEquals(IphonePlaceholder.ITEM_NEW, title.placeholder)
            assertEquals(listOf(IphoneSentences.placeholder(KIND_WORDS.getValue(kind)).shown()), title.args, "$kind: the kind's words")
            val name = assertIs<IphoneRow.Input>(b.row("$id.name"))
            assertEquals(IphoneInputKind.NAME, name.kind)
            assertNull(name.start, "$kind: no start")
            assertTrue(ids.none { it.startsWith("$id.") && it.endsWith(".notDrawn") }, "$kind: no line of a part not drawn: $ids")
            val save = b.press("$id.save")
            assertEquals(IphonePressStyle.MAIN, save.style)
            assertEquals(IphonePlaceholder.ITEM_SAVE, assertIs<IphoneText.Ph>(save.label).placeholder)
            assertEquals(listOf("$id.name"), save.sends)
            assertEquals(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Back>(b.row("$id.back")).label).placeholder)
            assertEquals(kind, assertNotNull(b.m.addingItem).kind)
            b.actions.askLeaveAddingItem(n)
            b.actions.leaveAddingItem(n)
            assertNull(b.m.addingItem)
        }

        // A press or a choice kept from an earlier editor does nothing in a later one.
        b.shared()
        val n1 = b.add("login")
        val keptBack = assertIs<IphoneRow.Back>(b.row("$NEW$n1.back")).tap
        val keptSave = b.press("$NEW$n1.save").tap
        val keptChoice = assertIs<IphoneRow.Pick>(b.row("$NEW$n1.into.$S1")).tap
        val opening = assertNotNull(b.m.addingItem).opening
        b.actions.askLeaveAddingItem(n1)
        b.actions.leaveAddingItem(n1)
        val n2 = b.add("login")
        assertNotEquals(n1, n2)
        keptBack.press(emptyMap())
        keptSave.press(mapOf("$NEW$n1.name" to "Kept"))
        keptChoice.press(emptyMap())
        b.actions.chooseAddingVault(n1, S1)
        b.actions.askLeaveAddingItem(n1)
        val answers = ArrayList<ActionResult?>()
        b.actions.saveAddingItem(opening, n1, "Kept", emptyMap()) { answers += it }
        val held = assertNotNull(b.m.addingItem)
        assertEquals(n2, held.number)
        assertNull(held.vaultId, "no choice held")
        assertFalse(held.leaveAsked, "no question")
        assertEquals(listOf<ActionResult?>(null), answers, "nothing launched")
        assertTrue(b.api.saves.isEmpty(), "the engine is not asked")
        b.crashes.none()
    }

    // ---- 3. the vault ----

    /** Attack: a choice drawn for one vault, a shared one chosen at the start, the line missing, a vault no longer offered held. */
    @Test
    fun theVaultChoice() {
        val b = Bed()
        assertEquals(1, b.offered().size, "the bed: one vault")
        val one = b.add("note")
        assertTrue(b.ids().none { it.startsWith("$NEW$one.into.") }, "one vault: no choice")
        b.actions.askLeaveAddingItem(one)
        b.actions.leaveAddingItem(one)

        b.shared()
        val offered = b.offered()
        assertEquals(3, offered.size, "the bed: three vaults")
        val personal = offered.single { it.personal }
        val n = b.add("note")
        val id = "$NEW$n"
        val ids = b.ids()
        val at = ids.indexOf("$id.into.label")
        assertEquals(ids.indexOf("$id.title") + 1, at, "the label after the title")
        assertEquals(IphonePlaceholder.ITEM_VAULT, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(b.row("$id.into.label")).text).placeholder)
        assertEquals(offered.map { "$id.into.${it.vaultId}" }, ids.subList(at + 1, at + 1 + offered.size), "one choice per vault")
        assertEquals("$id.name", ids[at + 1 + offered.size], "the name after the choices")
        for (c in offered) {
            val pick = assertIs<IphoneRow.Pick>(b.row("$id.into.${c.vaultId}"))
            assertEquals(c.name, assertIs<IphoneText.Plain>(pick.label).text)
            assertEquals(c.personal, pick.chosen, "${c.vaultId}: the personal one chosen at the start")
        }
        assertFalse("$id.into.sees" in ids, "personal: no line")

        assertIs<IphoneRow.Pick>(b.row("$id.into.$S1")).tap.press(emptyMap())
        assertEquals(S1, assertNotNull(b.m.addingItem).vaultId)
        assertTrue(assertIs<IphoneRow.Pick>(b.row("$id.into.$S1")).chosen, "the shared one chosen")
        assertFalse(assertIs<IphoneRow.Pick>(b.row("$id.into.${personal.vaultId}")).chosen)
        val after = b.ids()
        assertEquals(after.indexOf("$id.into.${offered.last().vaultId}") + 1, after.indexOf("$id.into.sees"), "the line under the choices")
        assertEquals(IphonePlaceholder.ITEM_SHARED_VAULT_SEES, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(b.row("$id.into.sees")).text).placeholder)

        // A vault no longer offered at the tap: nothing held.
        b.api.offered = offered.filter { it.vaultId != S2 }
        b.actions.chooseAddingVault(n, S2)
        assertEquals(S1, assertNotNull(b.m.addingItem).vaultId, "a vault not offered: nothing held")
        b.actions.chooseAddingVault(n, "k9-no-vault")
        assertEquals(S1, assertNotNull(b.m.addingItem).vaultId)
        b.actions.chooseAddingVault(n, personal.vaultId)
        assertEquals(personal.vaultId, assertNotNull(b.m.addingItem).vaultId)
        assertFalse("$id.into.sees" in b.ids(), "personal again: no line")
        b.crashes.none()
    }

    // ---- 4. the call ----

    /** Attack: a shared vault handed that was not chosen, the first offered one handed for none, an item id, a text filled, a second save. */
    @Test
    fun theSaveCallForEachKind() {
        for (kind in KINDS) {
            // A shared one chosen.
            val c = Bed()
            c.shared()
            val n = c.add(kind)
            assertIs<IphoneRow.Pick>(c.row("$NEW$n.into.$S2")).tap.press(emptyMap())
            c.save(n, "Fresh $kind")
            val asked = c.api.saves.single()
            assertEquals(kind, asked.kind, "$kind: the kind's save, once")
            assertNull(asked.itemId, "$kind: a null item id")
            assertEquals(S2, asked.vaultId, "$kind: the chosen one")
            when (kind) {
                "login" -> {
                    val i = assertNotNull(asked.login)
                    assertEquals("Fresh $kind", i.name)
                    assertEquals(listOf("", "", "", ""), listOf(i.username, i.password, i.notes, i.totp), "every other text empty")
                    assertEquals(listOf(""), i.uris, "the address as built from an empty field")
                    assertFalse(i.favorite)
                }
                "card" -> {
                    val i = assertNotNull(asked.card)
                    assertEquals("Fresh $kind", i.name)
                    assertEquals(List(7) { "" }, listOf(i.cardholder, i.number, i.expMonth, i.expYear, i.securityCode, i.postalCode, i.notes))
                    assertFalse(i.favorite)
                }
                else -> {
                    val i = assertNotNull(asked.note)
                    assertEquals("Fresh $kind", i.name)
                    assertEquals("", i.text)
                    assertFalse(i.favorite)
                }
            }
            c.crashes.none()

            // Nothing chosen: the personal one, though shared ones are offered.
            val p = Bed()
            p.shared()
            val pn = p.add(kind)
            p.save(pn, "Mine")
            assertEquals(FakeVaultContent.PERSONAL_VAULT_ID, p.api.saves.single().vaultId, "$kind: the personal one")
            p.crashes.none()

            // No personal one offered, shared ones are: null, never the first offered.
            val q = Bed()
            q.shared()
            q.fake().dropPersonalVault()
            q.seen()
            val offered = q.offered()
            assertTrue(offered.size > 1 && offered.none { it.personal }, "the bed: shared vaults only")
            val qn = q.add(kind)
            assertTrue(q.rows().filterIsInstance<IphoneRow.Pick>().none { it.chosen }, "$kind: none chosen")
            q.save(qn, "Nowhere")
            val none = q.api.saves.single()
            assertNull(none.vaultId, "$kind: no vault handed")
            q.crashes.none()
        }
    }

    // ---- 5. after it ----

    /** Attack: a done save keeping the editor, a reason swallowed, two saves at once, a late answer closing a later editor. */
    @Test
    fun theAnswers() {
        val b = Bed()
        val n = b.add("note")
        b.save(n, "Fresh")
        assertNull(b.m.addingItem, "done: the editor is gone")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list stands")
        assertTrue(b.fake().state.items.any { it.name == "Fresh" }, "the engine's list holds the item")
        assertTrue(assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.size == 2)
        b.crashes.none()

        val f = Bed()
        val fn = f.add("login")
        f.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val answers = ArrayList<ActionResult?>()
        f.actions.saveAddingItem(assertNotNull(f.m.addingItem).opening, fn, "Refused", emptyMap()) { answers += it }
        val said = assertNotNull(message(answers.single()), "the bed: a failure with its message")
        assertEquals(fn, f.m.addingItem?.number, "the editor stays")
        val line = assertIs<IphoneRow.Line>(f.row("$NEW$fn.said"))
        assertEquals(IphoneLineLook.ERROR, line.look)
        assertEquals(said, line.text.shown())
        val ids = f.ids()
        assertEquals("$NEW$fn.save", ids[ids.indexOf("$NEW$fn.said") + 1])
        f.save(fn, "Again")
        assertEquals(2, f.api.saves.size, "a second save is called")
        assertNull(f.m.addingItem)
        f.crashes.none()

        // While a save runs, a second press starts none.
        val r = Bed()
        val rn = r.add("note")
        r.api.holding = true
        r.save(rn, "Held")
        assertTrue(assertNotNull(r.m.addingItem).saving)
        r.save(rn, "Second")
        val second = ArrayList<ActionResult?>()
        r.actions.saveAddingItem(assertNotNull(r.m.addingItem).opening, rn, "Second", emptyMap()) { second += it }
        assertEquals(listOf<ActionResult?>(null), second, "nothing launched")
        assertEquals(1, r.api.saves.size, "one save")
        r.api.release()
        assertNull(r.m.addingItem)
        r.crashes.none()

        // While its save runs, asking to leave and the leaving's yes do nothing: the editor takes the answer.
        val l = Bed()
        val ln = l.add("note")
        l.actions.askLeaveAddingItem(ln)
        assertTrue(assertNotNull(l.m.addingItem).leaveAsked, "the bed: the question stands")
        l.api.holding = true
        l.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        l.save(ln, "Late")
        l.actions.leaveAddingItem(ln)
        assertEquals(ln, l.m.addingItem?.number, "the yes does nothing while it saves")
        l.actions.keepAddingItem(ln)
        assertFalse(assertNotNull(l.m.addingItem).leaveAsked, "the bed: the question closed")
        l.actions.askLeaveAddingItem(ln)
        assertFalse(assertNotNull(l.m.addingItem).leaveAsked, "no question while it saves")
        l.actions.leaveAddingItem(ln)
        assertEquals(ln, l.m.addingItem?.number, "the editor stands while it saves")
        l.api.release()
        val stands = assertNotNull(l.m.addingItem, "the editor stands after the answer")
        assertEquals(ln, stands.number)
        assertFalse(stands.saving)
        assertNotNull(stands.said, "its message held")
        assertEquals(1, l.api.saves.size)
        l.crashes.none()
    }

    // ---- 6. leaving ----

    /** Attack: back closing at once, keep closing, yes saving, the editor kept past a lock or a sign-out, a page opened under it. */
    @Test
    fun leavingTheEditor() {
        val b = Bed()
        val n = b.add("login")
        val id = "$NEW$n"
        assertIs<IphoneRow.Back>(b.row("$id.back")).tap.press(emptyMap())
        assertEquals(n, b.m.addingItem?.number, "back closes nothing")
        val ask = assertIs<IphoneRow.Ask>(b.row("$id.leave.ask"))
        assertEquals("$id.leave.ask", b.ids().filter { it.startsWith("$id.") }.let { it[it.indexOf("$id.save") + 1] }, "the question in place")
        assertEquals(IphonePlaceholder.ITEM_DISCARD_TITLE, assertIs<IphoneText.Ph>(ask.question).placeholder)
        val body = assertIs<IphoneRow.Line>(ask.body.single())
        assertEquals("$id.leave.ask.line", body.id)
        assertEquals(IphonePlaceholder.ITEM_DISCARD_BODY, assertIs<IphoneText.Ph>(body.text).placeholder)
        assertEquals("$id.leave.yes", ask.yes.id)
        assertEquals(IphonePlaceholder.ITEM_DISCARD, assertIs<IphoneText.Ph>(ask.yes.label).placeholder)
        val keep = ask.no
        assertEquals("$id.leave.keep", keep.id)
        assertEquals(IphonePlaceholder.ITEM_KEEP_EDITING, assertIs<IphoneText.Ph>(keep.label).placeholder)
        keep.tap.press(emptyMap())
        assertFalse(assertNotNull(b.m.addingItem).leaveAsked, "keep: the editor stays")
        assertFalse("$id.leave.ask" in b.ids())
        assertIs<IphoneRow.Back>(b.row("$id.back")).tap.press(emptyMap())
        assertIs<IphoneRow.Ask>(b.row("$id.leave.ask")).yes.tap.press(emptyMap())
        assertNull(b.m.addingItem, "yes: gone")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list stands")
        assertTrue(b.api.saves.isEmpty(), "nothing saved")
        assertEquals(1, b.fake().state.items.size)

        // While it stands, no item's page and no item's editor opens.
        b.add("note")
        b.actions.openItem(b.item)
        assertNull(b.m.itemOnShow.value, "no page under the editor")
        b.actions.openItemEditor(b.item)
        assertNull(b.m.itemOnShow.value)
        assertNotNull(b.m.addingItem)

        // A lock and a sign-out take it away.
        b.lock()
        assertNull(b.m.addingItem, "gone at a lock")
        b.unlock()
        assertNull(b.m.addingItem)
        assertTrue(IphoneVaultRows.SEARCH in b.ids())
        b.add("card")
        b.m.run({ signOut() })
        b.seen()
        assertNull(b.m.addingItem, "gone at a sign-out")
        assertFalse(b.m.addKindsAsked)
        b.crashes.none()
    }

    // ---- 6b. told without a further press ----

    /** Attack: a held state that changes and is never told, so the screen shows the old rows until some other press. */
    @Test
    fun everyChangeIsToldAndReadAsTheNewRows() {
        // A late Failed answer with a message.
        val f = Bed()
        f.shared()
        val n = f.add("login")
        f.parts.clear()
        assertIs<IphoneRow.Pick>(f.row("$NEW$n.into.$S1")).tap.press(emptyMap())
        assertTrue(f.parts.isNotEmpty(), "the choice is told")
        assertTrue(assertIs<IphoneRow.Pick>(f.row("$NEW$n.into.$S1")).chosen, "the choice read as chosen")
        f.api.holding = true
        f.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        f.save(n, "Late")
        f.parts.clear()
        f.api.release()
        assertTrue(f.parts.isNotEmpty(), "the failed answer is told")
        assertTrue("$NEW$n.said" in f.ids(), "the message read")
        assertTrue(f.press("$NEW$n.save").enabled, "the save free again")

        // A late Ok answer.
        val o = Bed()
        val on = o.add("note")
        o.api.holding = true
        o.save(on, "Later")
        o.parts.clear()
        o.api.release()
        assertTrue(o.parts.isNotEmpty(), "the done answer is told")
        assertTrue(IphoneVaultRows.SEARCH in o.ids(), "the list read")
        assertTrue(o.ids().none { it.startsWith(NEW) })

        // The leaving yes.
        val ln = o.add("card")
        assertIs<IphoneRow.Back>(o.row("$NEW$ln.back")).tap.press(emptyMap())
        o.parts.clear()
        assertIs<IphoneRow.Ask>(o.row("$NEW$ln.leave.ask")).yes.tap.press(emptyMap())
        assertTrue(o.parts.isNotEmpty(), "the leaving is told")
        assertTrue(IphoneVaultRows.SEARCH in o.ids() && o.ids().none { it.startsWith(NEW) }, "the list read")

        // A lock.
        o.add("note")
        o.parts.clear()
        o.lock()
        assertTrue(o.parts.isNotEmpty(), "the lock is told")
        assertTrue(o.ids().none { it.startsWith(NEW) }, "no editor read")
        f.crashes.none()
        o.crashes.none()
    }

    // ---- 7. ids, scenes, no text held ----

    /** Attack: an id twice, a scene that no longer builds, the new calls missing from the fault table, a typed name held. */
    @Test
    fun idsScenesTheFaultTableAndNoTextHeld() {
        val b = Bed()
        b.shared()
        assertEquals(b.ids().toSet().size, b.ids().size, "the list: no id twice")
        b.tap(ADD)
        assertEquals(b.ids().toSet().size, b.ids().size, "the kinds: no id twice")
        b.tap("$ADD.login")
        val n = assertNotNull(b.m.addingItem).number
        assertIs<IphoneRow.Pick>(b.row("$NEW$n.into.$S1")).tap.press(emptyMap())
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        b.save(n, "k9-typed-name")
        assertNotNull(b.m.addingItem?.said, "the bed: said")
        assertIs<IphoneRow.Back>(b.row("$NEW$n.back")).tap.press(emptyMap())
        assertEquals(b.ids().toSet().size, b.ids().size, "the editor, its choices, its message and its question: no id twice")
        val held = assertNotNull(b.m.addingItem)
        assertFalse(held.toString().contains("k9-typed-name"), "the hold holds no typed text")
        assertTrue(watchedOf(b.m).none { shownText(it.second.value).contains("k9-typed-name") }, "no flow holds it")
        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            assertTrue(IphoneScreens(m, c.scope, {}).rows.rows.isNotEmpty(), "$scene builds")
            c.none()
        }
        val names = listOf(
            "actions.askAddKinds", "actions.cancelAddKinds", "actions.openAddingItem", "actions.chooseAddingVault",
            "actions.askLeaveAddingItem", "actions.keepAddingItem", "actions.leaveAddingItem", "actions.saveAddingItem",
        )
        for (name in names) assertEquals(1, faultRows.count { it.name == name }, "$name: its row stands")
        b.crashes.none()
    }

    // ---- 8. one editor after another ----

    /** Attack: a shared vault chosen in an earlier editor carried into a later one and handed at its Save. */
    @Test
    fun anEarlierChoiceIsNotCarried() {
        val b = Bed()
        b.shared()
        val n1 = b.add("note")
        b.actions.chooseAddingVault(n1, S1)
        assertEquals(S1, b.m.addingItem?.vaultId, "the bed: chosen")
        b.actions.askLeaveAddingItem(n1)
        b.actions.leaveAddingItem(n1)
        assertNull(b.m.addingItem, "the bed: left")
        val n2 = b.add("note")
        assertNull(b.m.addingItem?.vaultId, "the later one holds no choice")
        assertTrue(assertIs<IphoneRow.Pick>(b.row("$NEW$n2.into.${FakeVaultContent.PERSONAL_VAULT_ID}")).chosen, "the personal one shown chosen")
        b.save(n2, "Second")
        assertEquals(listOf<String?>(FakeVaultContent.PERSONAL_VAULT_ID), b.api.saves.map { it.vaultId }, "the personal vault handed")
        b.crashes.none()
    }

    /** Attack: a late answer of an earlier editor closing or marking a later one, an item saved twice. */
    @Test
    fun aLateAnswerKeepsTheLaterEditor() {
        val b = Bed()
        val n1 = b.add("note")
        b.api.holding = true
        b.api.late = true
        val answers = ArrayList<ActionResult?>()
        b.actions.saveAddingItem(assertNotNull(b.m.addingItem).opening, n1, "First", emptyMap()) { answers += it }
        assertTrue(assertNotNull(b.m.addingItem).saving, "the bed: the save runs")
        b.lock()
        assertNull(b.m.addingItem, "the bed: gone at a lock")
        b.unlock()
        val n2 = b.add("card")
        b.api.holding = false
        b.api.late = false
        b.api.release()
        assertIs<ActionResult.Ok>(answers.single(), "the bed: the late answer is done")
        val stands = assertNotNull(b.m.addingItem, "the later editor stands")
        assertEquals(n2, stands.number)
        assertFalse(stands.saving)
        assertNull(stands.said)
        b.save(n2, "Second")
        assertNull(b.m.addingItem, "the later one saved")
        assertEquals(listOf("First", "Second"), b.api.saves.map { it.note?.name ?: it.card?.name }, "each asked once")
        assertTrue(b.fake().state.items.count { it.name == "First" } <= 1, "the earlier one at most once")
        assertEquals(1, b.fake().state.items.count { it.name == "Second" }, "the later one once")
        b.crashes.none()
    }

    /** Attack: a held vault no longer offered still shown chosen, its line still drawn, or handed at the Save. */
    @Test
    fun aHeldVaultNoLongerOfferedIsLetGo() {
        val b = Bed()
        b.shared()
        val offered = b.offered()
        val personal = offered.single { it.personal }.vaultId
        val n = b.add("login")
        assertIs<IphoneRow.Pick>(b.row("$NEW$n.into.$S1")).tap.press(emptyMap())
        assertEquals(S1, b.m.addingItem?.vaultId, "the bed: chosen")
        b.api.offered = offered.filter { it.vaultId != S1 }
        val picks = b.rows().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$NEW$n.into.") }
        assertEquals(listOf("$NEW$n.into.$personal"), picks.filter { it.chosen }.map { it.id }, "the personal one chosen again")
        assertFalse("$NEW$n.into.sees" in b.ids(), "no line under it")
        assertNull(b.m.addingItem?.vaultId, "let go")
        b.save(n, "Where")
        assertEquals(listOf<String?>(personal), b.api.saves.map { it.vaultId }, "the personal vault handed")
        b.crashes.none()
    }
}
