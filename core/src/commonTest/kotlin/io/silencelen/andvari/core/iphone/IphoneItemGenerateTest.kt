package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.iphone.IphoneTrustModel.EditField
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Generate press under a login's password in the iPhone's two item editors: over an empty field it puts the engine's
 * standard password into the field once, except that a login's kept stored password asks first over the empty field;
 * over a typed text it first asks, keeping only a salted mark of that text, and replaces only when the same text is
 * handed back; the generated text is held from the press until the field's next ask.
 */
class IphoneItemGenerateTest {
    /** The fake, its content answering every generator call with [answer] and holding saves unanswered while [holding]. */
    private class Generating(val fake: FakeAppApi) : AppApi by fake {
        val asked = ArrayList<GeneratorSettings>()
        var answer: String = MADE
        val saves = ArrayList<LoginInput>()
        var holding = false
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            val g = assertNotNull(gate, "the bed: a save is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun generatePassword(settings: GeneratorSettings): String {
                asked += settings
                return answer
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                saves += input
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                return inner.saveLogin(itemId, input, vaultId)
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
        val api = Generating(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        val login: String
        val card: String
        val note: String

        init {
            val f = fake()
            login = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("g7-user", STORED, listOf("https://g7.example"))))
            card = f.seedCard(v, "Visa", "4111111111111111", "07", "2031")
            note = f.seedNote(v, "Plans", "g7-note-text")
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())

        fun open(item: String) {
            if (m.itemOnShow.value != null) actions.closeItem()
            assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == item }.tap.press(emptyMap())
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        fun edit(item: String): Long {
            tap("$EDIT$item")
            return assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").number
        }

        fun add(kind: String): Long {
            if (m.itemOnShow.value != null) actions.closeItem()
            tap("$NEW_MENU.$kind")
            return assertNotNull(m.addingItem, "the bed: a new item's editor stands").number
        }

        /** A login's editor of either kind: the existing login's, or a new login's. */
        fun editor(existing: Boolean): Ed = if (existing) {
            open(login)
            Ed(this, true, edit(login))
        } else {
            Ed(this, false, add("login"))
        }

        fun lock() {
            tap(IphoneVaultRows.LOCK)
            seen()
        }

        fun stored(): String = fake().revealSecret(login, SecretField.PASSWORD).orEmpty()
    }

    /** One editor of a login on the bed, by its rows' ids. */
    private class Ed(val b: Bed, val existing: Boolean, val n: Long) {
        val id = (if (existing) EDIT else NEW) + n
        val field = "$id.password"

        fun input(): IphoneRow.Input = assertIs(b.row(field))
        fun reset(): Int = input().reset
        fun startTap(): IphoneStartTap = assertNotNull(input().start, "the bed: the password has a start")
        fun press(): IphoneRow.Press = b.press("$id.generate")
        fun gen(typed: String) = press().tap.press(mapOf(field to typed))

        /** Generate over the empty field until a password is made: a login's kept stored password is asked first. */
        fun genEmpty() {
            gen("")
            if (existing) gen("")
        }

        fun label(): IphonePlaceholder = assertIs<IphoneText.Ph>(press().label).placeholder
        fun noted(): Boolean = b.ids().any { it == "$id.generate.note" }

        /** The question of this editor while it stands; null where none stands or the editor went. */
        fun ask(): IphoneTrustModel.GenerateAsk? =
            if (existing) b.m.itemOnShow.value?.editor?.takeIf { it.number == n }?.generateAsk else b.m.addingItem?.takeIf { it.number == n }?.generateAsk

        /** This editor's hold of a generated text, the same object through every remake of the editor. */
        fun cell(): IphoneTrustModel.GeneratedHold = assertNotNull(
            if (existing) b.m.itemOnShow.value?.editor?.takeIf { it.number == n }?.generated else b.m.addingItem?.takeIf { it.number == n }?.generated,
            "the bed: the editor stands",
        )

        /** The model's own call for this editor's press, with [typed] as the handed text. */
        fun call(typed: String): Boolean = if (existing) {
            val page = assertNotNull(b.m.itemOnShow.value)
            b.actions.generateInItemEditor(page.itemId, page.opening, n, typed)
        } else {
            b.actions.generateInAddingItem(assertNotNull(b.m.addingItem).opening, n, typed)
        }

        /** The Save pressed with the name and [given] as the password, every other field empty. */
        fun save(given: String) {
            val p = b.press("$id.save")
            val typed = LinkedHashMap<String, String>()
            for (f in p.mayBeEmpty) typed[f] = ""
            typed[field] = given
            typed["$id.name"] = if (existing) "Bank" else "Made"
            p.tap.press(typed)
        }

        fun leave() {
            assertIs<IphoneRow.Back>(b.row("$id.back")).tap.press(emptyMap())
            assertIs<IphoneRow.Ask>(b.row("$id.leave.ask")).yes.tap.press(emptyMap())
        }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val NEW = "vault.item.new."
        const val NEW_MENU = "vault.new"
        const val STORED = "g7-stored-Word"
        const val MADE = "g7-Made-1-x"
        const val TYPED = "g7-typed-text"
        const val OTHER = "g7-other-text"
        val BOTH = listOf(true, false)
    }

    // ---- 1. drawn ----

    /** Attack: the press missing, misplaced, loud, under a card or a note, naming the wrong input, without the number, enabled while a save runs. */
    @Test
    fun drawnUnderALoginsPasswordInBothEditors() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            val ids = b.ids()
            if (existing) {
                // The stored password is kept: its Show press stands directly under it, the Generate press after that.
                assertEquals("${e.field}.show", ids[ids.indexOf(e.field) + 1], "$existing: the Show press directly after the password")
                assertEquals("${e.id}.generate", ids[ids.indexOf(e.field) + 2], "$existing: then the Generate press")
            } else {
                assertEquals("${e.id}.generate", ids[ids.indexOf(e.field) + 1], "$existing: directly after the password")
            }
            val p = e.press()
            assertEquals(IphonePressStyle.QUIET, p.style, "$existing: quiet")
            assertEquals(IphonePlaceholder.ITEM_GENERATE, e.label(), "$existing: the label")
            assertEquals(listOf(e.field), p.mayBeEmpty, "$existing: the password handed")
            assertEquals(emptyList<String>(), p.sends, "$existing: nothing needed")
            assertTrue(p.enabled, "$existing: enabled")
            assertFalse(e.noted(), "$existing: no note before a question")
            assertEquals(1, ids.count { it.endsWith(".generate") }, "$existing: one press")
            // While the save runs the press is not enabled, and the model's own call does nothing.
            b.api.holding = true
            e.save(TYPED)
            assertFalse(e.press().enabled, "$existing: not while saving")
            assertFalse(e.call(""), "$existing: no generate while saving")
            assertTrue(b.api.asked.isEmpty(), "$existing: the generator not called")
            b.api.release()
            b.crashes.none()
        }
        // No such press for a card or a note, in either editor.
        val b = Bed()
        for (item in listOf(b.card, b.note)) {
            b.open(item)
            val n = b.edit(item)
            assertTrue(b.ids().none { it.endsWith(".generate") || it.endsWith(".generate.note") }, "$item: no press")
            Ed(b, true, n).leave()
        }
        b.actions.closeItem()
        for (kind in listOf("card", "note")) {
            val n = b.add(kind)
            assertTrue(b.ids().none { it.endsWith(".generate") || it.endsWith(".generate.note") }, "$kind: no press")
            assertFalse(b.actions.generateInAddingItem(assertNotNull(b.m.addingItem).opening, n, ""), "$kind: the call does nothing")
            Ed(b, false, n).leave()
        }
        assertTrue(b.api.asked.isEmpty(), "the generator not called")
        b.crashes.none()
    }

    // ---- 2. over an empty field ----

    /** Attack: another setting, a second call, no reset, the text handed twice or never, the existing password not marked, the Save dropping it. */
    @Test
    fun overAnEmptyFieldTheStandardPasswordIsPutInOnce() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            val before = e.reset()
            e.genEmpty()
            assertEquals(listOf(GeneratorSettings.standard), b.api.asked, "$existing: the standard settings, once")
            assertEquals(before + 1, e.reset(), "$existing: the field is reset")
            assertEquals(IphonePlaceholder.ITEM_GENERATE, e.label(), "$existing: the label stays")
            assertEquals(MADE, e.startTap().start(), "$existing: the start answers the generated text")
            if (existing) {
                assertTrue(EditField.PASSWORD in assertNotNull(b.m.itemOnShow.value?.editor).handedOut, "handed out")
                // The stored password is never read: a second ask starts the field empty and kept again.
                assertEquals("", e.startTap().start(), "a second ask: empty, kept again")
                assertNotNull(e.input().kept, "a second ask: drawn kept again")
                assertEquals(STORED, b.stored(), "the stored password untouched before the Save")
            } else {
                assertNull(e.startTap().start(), "a second ask: nothing")
            }
            e.save(MADE)
            if (existing) {
                assertEquals(MADE, b.stored(), "the Save stores it")
            } else {
                assertEquals(MADE, b.api.saves.single().password, "the engine gets it")
            }
            b.crashes.none()
        }
    }

    // ---- 3. over a typed text ----

    /** Attack: a typed text replaced at the first press, replaced after it changed, the question kept after a generate. */
    @Test
    fun overATypedTextItAsksFirst() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            val r = e.reset()
            e.gen(TYPED)
            assertEquals(r, e.reset(), "$existing: the first press changes nothing")
            assertTrue(b.api.asked.isEmpty(), "$existing: nothing generated")
            assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE, e.label(), "$existing: the replace label")
            assertTrue(e.noted(), "$existing: the note stands")
            val ids = b.ids()
            assertEquals("${e.id}.generate.note", ids[ids.indexOf("${e.id}.generate") + 1], "$existing: directly under the press")
            val note = assertIs<IphoneRow.Line>(b.row("${e.id}.generate.note"))
            assertEquals(IphoneLineLook.QUIET, note.look)
            assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE_NOTE, assertIs<IphoneText.Ph>(note.text).placeholder)
            assertNull(e.cell().text, "$existing: nothing held")

            e.gen(TYPED)
            assertEquals(1, b.api.asked.size, "$existing: the same text: generated")
            assertEquals(r + 1, e.reset(), "$existing: the field reset")
            assertEquals(IphonePlaceholder.ITEM_GENERATE, e.label(), "$existing: the label is back")
            assertFalse(e.noted(), "$existing: the note gone")
            assertNull(e.ask(), "$existing: the question gone")
            assertEquals(MADE, e.startTap().start())

            // Changed after the question: nothing replaced, the question stands for the new text.
            e.gen(TYPED)
            e.gen(OTHER)
            assertEquals(1, b.api.asked.size, "$existing: another text: nothing generated")
            assertEquals(r + 1, e.reset(), "$existing: no reset")
            assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE, e.label(), "$existing: the question still stands")
            assertTrue(e.noted())
            e.gen(OTHER)
            assertEquals(2, b.api.asked.size, "$existing: the new text handed again: generated")
            assertEquals(r + 2, e.reset())
            assertEquals(MADE, e.startTap().start())

            // Emptied after the question: a kept stored password asks over the empty text first; the next press generates.
            e.gen(TYPED)
            e.genEmpty()
            assertEquals(3, b.api.asked.size, "$existing: the empty text: generated")
            assertEquals(r + 3, e.reset())
            assertNull(e.ask())
            b.crashes.none()
        }
    }

    // ---- 4. nothing kept ----

    /** Attack: the typed text kept or drawn, a mark without salt, the generated text kept after its ask, a Save, a leaving or a lock. */
    @Test
    fun noTypedTextIsKeptAndTheGeneratedOneOnlyUntilItsAsk() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            e.gen(TYPED)
            val first = assertNotNull(e.ask(), "$existing: the question stands")
            assertFalse(first.digest.contentEquals(TYPED.encodeToByteArray()), "$existing: the mark is not the text")
            assertNull(e.cell().text, "$existing: nothing held")
            assertTrue(b.ids().none { it.contains(TYPED) }, "$existing: no id holds it")
            assertTrue(b.rows().filterIsInstance<IphoneRow.Line>().none { it.text.shown().contains(TYPED) }, "$existing: no line holds it")
            e.gen(OTHER)
            e.gen(TYPED)
            val again = assertNotNull(e.ask())
            assertFalse(first.digest.contentEquals(again.digest), "$existing: two asks over the same text, two marks")
            assertFalse(first.salt.contentEquals(again.salt), "$existing: two salts")

            // Held from the press until the first ask, then gone.
            e.gen(TYPED)
            assertEquals(MADE, e.cell().text, "$existing: held after the press")
            assertEquals(MADE, e.startTap().start())
            assertNull(e.cell().text, "$existing: gone after its ask")

            // Gone at a Save's press, never handed out later.
            e.genEmpty()
            val cell = e.cell()
            b.api.holding = true
            e.save(TYPED)
            assertNull(cell.text, "$existing: gone at the Save's press")
            assertNotEquals(MADE, e.startTap().start(), "$existing: not handed out after the Save's press")
            b.api.release()
            b.crashes.none()
        }
        for (existing in BOTH) {
            // Gone at the leaving's yes.
            val b = Bed()
            val e = b.editor(existing)
            e.genEmpty()
            val cell = e.cell()
            val tap = e.startTap()
            e.leave()
            assertNull(cell.text, "$existing: gone at the leaving")
            assertNull(tap.start(), "$existing: not handed out after the leaving")
            // Gone at a lock.
            val k = b.editor(existing)
            k.genEmpty()
            val kept = k.cell()
            val kTap = k.startTap()
            b.lock()
            assertNull(kept.text, "$existing: gone at a lock")
            assertNull(kTap.start(), "$existing: not handed out after a lock")
            b.crashes.none()
        }
    }

    /** Attack: a second press that only asks lets go of the generated text before the field asked its start, so it is lost. */
    @Test
    fun aSecondPressBeforeTheStartWasAskedKeepsTheGeneratedText() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            e.genEmpty()
            assertEquals(1, b.api.asked.size, "$existing: the bed: one password made")
            // A fast second tap hands the field's old text before the field asked its start.
            e.gen(TYPED)
            assertEquals(1, b.api.asked.size, "$existing: nothing made anew")
            assertEquals(MADE, e.startTap().start(), "$existing: the start answers the first generated text")
            if (existing) {
                // Never the stored password: after its one hand-out the field starts empty and kept again.
                assertEquals("", e.startTap().start(), "$existing: handed once")
                assertNotNull(e.input().kept, "$existing: kept again")
            } else {
                assertNull(e.startTap().start(), "$existing: handed once")
            }
            b.crashes.none()
        }
    }

    /**
     * Attack: a stored password replaced at the first press over the kept, empty field; the question not shown or not
     * noted; a login with no stored password asked first too.
     */
    @Test
    fun storedPasswordIsAskedBeforeItIsReplaced() {
        val b = Bed()
        val e = b.editor(true)
        val r = e.reset()
        e.gen("")
        assertTrue(b.api.asked.isEmpty(), "the first press over the kept password generates nothing")
        assertEquals(STORED, b.stored(), "the first press leaves the stored password")
        assertEquals(r, e.reset(), "the first press changes nothing in the field")
        assertNotNull(e.ask(), "the question stands")
        assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE, e.label(), "the question is shown")
        assertTrue(e.noted(), "the question's note is shown")
        assertNull(e.cell().text, "nothing held")
        e.gen("")
        assertEquals(1, b.api.asked.size, "the second press replaces it")
        assertEquals(r + 1, e.reset(), "the field is reset")
        assertEquals(IphonePlaceholder.ITEM_GENERATE, e.label(), "the label is back")
        assertFalse(e.noted(), "the note is gone")
        assertEquals(MADE, e.startTap().start(), "the start answers the generated text")
        e.save(MADE)
        assertEquals(MADE, b.stored(), "the Save stores it")

        // A login with no stored password keeps filling at the first press.
        val f = b.fake()
        val bare = f.seed(b.v, ItemDoc(type = "login", name = "Bare", login = LoginData("g7-bare", "", emptyList())))
        b.seen()
        b.open(bare)
        val n = b.edit(bare)
        val k = Ed(b, true, n)
        k.gen("")
        assertEquals(2, b.api.asked.size, "no stored password: made at the first press")
        assertEquals(MADE, k.startTap().start())
        b.crashes.none()
    }

    // ---- 5. faults and wrong editors ----

    /** Attack: an empty answer put in the field or held, the fault unsaid, a press or a start of one editor acting in another. */
    @Test
    fun aFaultChangesNothingAndNoEditorActsInAnother() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            val r = e.reset()
            b.api.answer = ""
            e.genEmpty()
            assertEquals(1, b.api.asked.size, "$existing: called")
            assertEquals(r, e.reset(), "$existing: no reset")
            assertNull(e.cell().text, "$existing: nothing held")
            assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "$existing: the fault is said")
            // A question that stood stands as before.
            e.gen(TYPED)
            val asked = assertNotNull(e.ask())
            e.gen(TYPED)
            assertEquals(r, e.reset(), "$existing: no reset over the question")
            assertEquals(IphonePlaceholder.ITEM_GENERATE_REPLACE, e.label(), "$existing: the question as before")
            assertTrue(asked === e.ask(), "$existing: the same question")
            b.api.answer = MADE

            // A press and a start kept from this editor do nothing in a later one.
            val oldPress = e.press()
            val oldTap = e.startTap()
            e.leave()
            val later = b.editor(existing)
            assertNotEquals(e.n, later.n)
            later.genEmpty()
            assertEquals(MADE, later.cell().text, "$existing: the later editor holds its text")
            assertNull(oldTap.start(), "$existing: the earlier start gets nothing")
            assertEquals(MADE, later.cell().text, "$existing: still held for the later editor")
            val calls = b.api.asked.size
            val laterReset = later.reset()
            oldPress.tap.press(mapOf(e.field to ""))
            assertFalse(e.call(""), "$existing: the earlier number does nothing")
            assertEquals(calls, b.api.asked.size, "$existing: no generator call for the earlier editor")
            assertEquals(laterReset, later.reset(), "$existing: no reset in the later editor")
            assertEquals(MADE, later.startTap().start(), "$existing: the later editor's own ask")
            b.crashes.none()
        }
    }

    // ---- 6. the Save's rule ----

    /** Attack: a password never handed out saved empty over the stored one, a failed generate counting as handed out. */
    @Test
    fun theSavesRuleHolds() {
        val b = Bed()
        val e = b.editor(true)
        e.save("")
        assertEquals(STORED, b.stored(), "never pressed, never handed out: kept")
        val k = b.editor(true)
        b.api.answer = ""
        k.genEmpty()
        k.save("")
        assertEquals(STORED, b.stored(), "a generate that failed hands nothing out: kept")
        b.api.answer = MADE
        val a = b.editor(false)
        a.gen("")
        val handed = assertNotNull(a.startTap().start())
        a.save(handed)
        assertEquals(MADE, b.api.saves.last().password, "the new login gets the text the form hands back")
        b.crashes.none()
    }

    // ---- 7. lists ----

    /** Attack: an id twice once the press or its note is drawn, a scene of the fakes that no longer builds. */
    @Test
    fun noIdTwiceAndEverySceneBuilds() {
        for (existing in BOTH) {
            val b = Bed()
            val e = b.editor(existing)
            var ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "$existing: drawn")
            e.gen(TYPED)
            ids = b.ids()
            assertEquals(ids.size, ids.toSet().size, "$existing: the question standing")
            b.crashes.none()
        }
        for (scene in FakeScene.entries) {
            val crashes = Crashes()
            val m = model(fake(scene), crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val out = ArrayList<IphoneRow>()
            IphoneForm.walk(screens.rows.rows) { out += it }
            assertTrue(out.isNotEmpty(), "$scene: a list")
            crashes.none()
        }
    }
}
