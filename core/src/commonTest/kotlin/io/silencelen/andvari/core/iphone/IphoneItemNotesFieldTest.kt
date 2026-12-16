package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.iphone.IphoneTrustModel.EditField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notes in the iPhone's item editor, for a login, a card and a note: the last field, of many lines, starting with
 * the item's present notes read at the ask, saved exactly as typed, and never saved empty where their start was not
 * handed out by this editor.
 */
class IphoneItemNotesFieldTest {
    /**
     * The fake with its ask, counting the saves asked of its content and not reading the secret fields of [unread]: the
     * ask answers nothing for them, as the content's own read does.
     */
    private class Reading(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val saves = ArrayList<String?>()
        val unread = HashSet<SecretField>()
        private var handed: Content? = null

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            if (field in unread) return onResult(null)
            fake.requestSecret(itemId, field, use, onResult)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? =
                if (field in unread) null else inner.revealSecret(itemId, field)

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveCard(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                saves += itemId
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
        val api = Reading(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        val login: String
        val bare: String
        val card: String
        val note: String

        init {
            val f = fake()
            login = f.seed(
                v,
                ItemDoc(type = "login", name = "Bank", notes = NOTES, favorite = true, login = LoginData("rowan-k", "k9-held-word", listOf("https://bank.example"))),
            )
            bare = f.seed(v, ItemDoc(type = "login", name = "Bare", login = LoginData(null, null, emptyList())))
            card = f.seed(v, ItemDoc(type = "card", name = "Visa", notes = NOTES, card = CardData(number = "4111111111111111", expMonth = "07", expYear = "2031")))
            note = f.seedNote(v, "Plans", NOTES)
            // These cases are of the editor's notes, not of the ask (IphoneOneRoadTest has those): it is off.
            api.fake.askOff()
            seen()
        }

        val kinds: List<String> get() = listOf(login, card, note)

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        fun open(id: String) {
            if (m.itemOnShow.value != null) actions.closeItem()
            assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }

        fun edit(item: String): Long {
            assertIs<IphoneRow.Press>(row("$EDIT$item")).tap.press(emptyMap())
            return assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").number
        }

        fun input(n: Long, field: String): IphoneRow.Input = assertIs(row("$EDIT$n.$field"))
        fun start(n: Long, field: String): IphoneStartTap = assertNotNull(input(n, field).start, "the bed: $field has a start")
        fun marks(): Set<EditField> = assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").handedOut.toSet()

        /** The Show press under the kept [field] of the editor [n], tapped: the stored secret comes through the ask. */
        fun show(n: Long, field: String) {
            assertIs<IphoneRow.Press>(row("$EDIT$n.$field.show")).tap.press(emptyMap())
        }

        /** The save press of the editor [n] tapped with [typed]; every input it names as one that may be empty gets the empty text unless typed. */
        fun save(n: Long, name: String, typed: Map<String, String>) {
            val p = assertIs<IphoneRow.Press>(row("$EDIT$n.save"))
            val empty = p.mayBeEmpty.associateWith { "" }
            p.tap.press(mapOf("$EDIT$n.name" to name) + empty + typed.mapKeys { "$EDIT$n.${it.key}" })
        }

        fun leave(n: Long) {
            assertIs<IphoneRow.Back>(row("$EDIT$n.back")).tap.press(emptyMap())
            assertIs<IphoneRow.Ask>(row("$EDIT$n.leave.ask")).yes.tap.press(emptyMap())
            assertNull(m.itemOnShow.value?.editor, "the bed: the editor closed")
        }

        /** Every value of the item but its name and time, its secrets read from the engine. */
        fun view(item: String): Map<String, Any?> {
            val f = fake()
            val d = assertNotNull(f.itemDetail(item), "the bed: the item stands")
            return mapOf(
                "password" to f.revealSecret(item, SecretField.PASSWORD).orEmpty(),
                "totp" to f.revealSecret(item, SecretField.TOTP_SECRET).orEmpty(),
                "number" to f.revealSecret(item, SecretField.CARD_NUMBER).orEmpty(),
                "code" to f.revealSecret(item, SecretField.CARD_CODE).orEmpty(),
                "notes" to f.revealSecret(item, SecretField.NOTES).orEmpty(),
                "rest" to d.copy(name = "", updatedAt = 0L, hasNotes = false),
            )
        }

        fun nameOf(item: String): String = assertNotNull(fake().itemDetail(item)).name
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val NOTES = "k9-one\nk9-two\nk9-three"
        val LOGIN = listOf("username", "password", "address", "totp")
        val CARD = listOf("cardholder", "cardNumber", "expMonth", "expYear", "cardCode", "postalCode")
    }

    // ---- 1. drawn ----

    /** Attack: the notes missing for a kind, not last, of one line, learned, echoed, with no start, or not named by the save. */
    @Test
    fun drawnLastForEveryKind() {
        val b = Bed()
        for (item in b.kinds) {
            b.open(item)
            val n = b.edit(item)
            val ids = b.ids()
            val at = ids.indexOf("$EDIT$n.notes")
            assertTrue(at > 0, "$item: the notes stand")
            val next = ids.first { it == "$EDIT$n.save" || it.startsWith("${IphoneItemEditRows.EDITOR}.$n.") }
            // Kept notes (every kind here holds some) have their Show press directly under them, then the files or the save.
            assertEquals("$EDIT$n.notes.show", ids.getOrNull(at + 1), "$item: the notes' Show press directly under them")
            assertEquals(next, ids.getOrNull(at + 2), "$item: then the files, or else the save")
            val input = b.input(n, "notes")
            assertNotNull(input.kept, "$item: the stored notes are kept")
            assertEquals(IphoneInputKind.NO_LEARN, input.kind, item)
            assertTrue(input.lines, "$item: many lines")
            assertEquals(IphonePlaceholder.ITEM_NOTES, assertIs<IphoneText.Ph>(input.label).placeholder, item)
            assertFalse(input.echo, "$item: not echoed")
            assertNotNull(input.start, "$item: a start")
            val p = assertIs<IphoneRow.Press>(b.row("$EDIT$n.save"))
            assertEquals(listOf("$EDIT$n.name"), p.sends)
            val fields = when (item) {
                b.login -> LOGIN + "notes"
                b.card -> CARD + "notes"
                else -> listOf("notes")
            }
            assertEquals(fields.map { "$EDIT$n.$it" }, p.mayBeEmpty, item)
            b.leave(n)
        }
        b.crashes.none()
    }

    // ---- 2. the start ----

    /**
     * Attack: stored notes read at the editor's opening, the lines joined or trimmed after a Show, the shown text handed
     * twice, answered after leaving or in a later editor, a Show the ask cannot answer leaving the field unkept, or kept
     * notes for an item without any.
     */
    @Test
    fun startAnswersThePresentNotesAtTheAsk() {
        val b = Bed()
        for (item in b.kinds) {
            b.open(item)
            val n = b.edit(item)
            // Kept: the start is the empty text and nothing of the notes was read.
            assertEquals("", b.start(n, "notes").start(), "$item: kept, the empty start")
            assertNotNull(b.input(n, "notes").kept, "$item: drawn kept")
            b.show(n, "notes")
            assertNull(b.input(n, "notes").kept, "$item: shown, no longer kept")
            assertTrue(b.ids().none { it == "$EDIT$n.notes.show" }, "$item: no Show press once shown")
            val tap = b.start(n, "notes")
            assertEquals(NOTES, tap.start(), "$item: three lines, at the ask after the Show")
            assertTrue(EditField.NOTES in b.marks(), "$item: marked")
            assertEquals("", tap.start(), "$item: handed out once; a second ask starts it kept again")
            b.leave(n)
            assertNull(tap.start(), "$item: after the leaving yes")
            val k = b.edit(item)
            assertNull(tap.start(), "$item: in a later editor")
            assertTrue(b.marks().isEmpty(), "$item: the later editor holds no mark")
            assertNotNull(b.input(k, "notes").kept, "$item: a later editor keeps them again")
            b.leave(k)
        }
        // Read at the Show: notes the ask cannot answer then are not shown, and the field stays kept.
        b.open(b.login)
        val n = b.edit(b.login)
        b.api.unread += SecretField.NOTES
        b.show(n, "notes")
        b.api.unread -= SecretField.NOTES
        assertNotNull(b.input(n, "notes").kept, "a Show the ask did not answer: still kept")
        assertEquals("", b.start(n, "notes").start(), "and the start is the empty text")
        b.leave(n)
        b.open(b.bare)
        val k = b.edit(b.bare)
        assertNull(b.input(k, "notes").kept, "no notes: nothing kept")
        assertTrue(b.ids().none { it == "$EDIT$k.notes.show" }, "no notes: no Show press")
        assertEquals("", b.start(k, "notes").start(), "no notes: the empty text")
        assertTrue(EditField.NOTES in b.marks(), "the empty start is handed out")
        b.crashes.none()
    }

    // ---- 3. as typed ----

    /** Attack: line breaks trimmed or changed, another value lost with the notes. */
    @Test
    fun savedExactlyAsTyped() {
        val typed = "\nk9-first\n\nk9-second\n"
        for (pick in 0 until 3) {
            val b = Bed()
            val item = b.kinds[pick]
            val before = b.view(item)
            val name = b.nameOf(item)
            b.open(item)
            val n = b.edit(item)
            b.show(n, "notes")
            assertEquals(NOTES, b.start(n, "notes").start())
            b.save(n, name, mapOf("notes" to typed))
            assertEquals(listOf<String?>(item), b.api.saves, "$item: saved")
            assertEquals(before + ("notes" to typed), b.view(item), "$item: the notes alone changed")
            assertEquals(name, b.nameOf(item))
            b.crashes.none()
        }
    }

    // ---- 4. never saw it, never lost it ----

    /**
     * Attack: kept notes saved empty over the notes (never asked, or asked kept); shown and emptied not saved; shown and
     * missing from the save's typed texts saved anyway; typed and never shown dropped.
     */
    @Test
    fun notesNeverStartedAreNeverSavedEmpty() {
        for (pick in 0 until 3) {
            // Never asked, sent empty: the notes stand.
            val b = Bed()
            val item = b.kinds[pick]
            val before = b.view(item)
            b.open(item)
            val n = b.edit(item)
            b.save(n, b.nameOf(item), mapOf("notes" to ""))
            assertEquals(listOf<String?>(item), b.api.saves, "$item: saved")
            assertEquals(before, b.view(item), "$item: the notes stand")
            b.crashes.none()

            // Asked while kept (the empty start handed out), sent back empty: the notes still stand.
            val e = Bed()
            val keptBefore = e.view(item)
            e.open(item)
            val ke = e.edit(item)
            assertEquals("", e.start(ke, "notes").start())
            e.save(ke, e.nameOf(item), mapOf("notes" to ""))
            assertEquals(listOf<String?>(item), e.api.saves, "$item: saved")
            assertEquals(keptBefore, e.view(item), "$item: kept notes stand")
            e.crashes.none()

            // Shown, sent back empty: the notes are gone.
            val c = Bed()
            val was = c.view(item)
            c.open(item)
            val k = c.edit(item)
            c.show(k, "notes")
            assertEquals(NOTES, c.start(k, "notes").start())
            c.save(k, c.nameOf(item), mapOf("notes" to ""))
            assertEquals(listOf<String?>(item), c.api.saves, "$item: saved")
            assertEquals(was + ("notes" to ""), c.view(item), "$item: the notes emptied")
            c.crashes.none()

            // Shown and handed out, then missing from the typed texts: nothing is saved.
            val g = Bed()
            val stood = g.view(item)
            g.open(item)
            val h = g.edit(item)
            g.show(h, "notes")
            assertEquals(NOTES, g.start(h, "notes").start())
            val p = assertIs<IphoneRow.Press>(g.row("$EDIT$h.save"))
            p.tap.press(mapOf("$EDIT$h.name" to g.nameOf(item)) + p.mayBeEmpty.filter { !it.endsWith(".notes") }.associateWith { "" })
            assertTrue(g.api.saves.isEmpty(), "$item: shown notes missing from the save: nothing saved")
            assertEquals(stood, g.view(item))
            g.crashes.none()

            // Typed, never asked: the text is saved.
            val d = Bed()
            val held = d.view(item)
            d.open(item)
            val j = d.edit(item)
            d.save(j, d.nameOf(item), mapOf("notes" to "k9-new"))
            assertEquals(listOf<String?>(item), d.api.saves, "$item: saved")
            assertEquals(held + ("notes" to "k9-new"), d.view(item), "$item: the typed text")
            d.crashes.none()
        }
    }

    // ---- 5. a stored secret the ask cannot answer ----

    /**
     * Attack: a Show the ask cannot answer leaving the field unkept or marked, so that an empty save clears the notes; the
     * save reading a secret again; a shown and handed-out password saved empty although the person never emptied it.
     */
    @Test
    fun aShowNotAnsweredKeepsTheSecretAndTheSaveReadsNothing() {
        for (pick in 0 until 3) {
            val b = Bed()
            val item = b.kinds[pick]
            val before = b.view(item)
            b.open(item)
            val n = b.edit(item)
            b.api.unread += SecretField.NOTES
            b.show(n, "notes")
            assertNotNull(b.input(n, "notes").kept, "$item: still kept")
            assertTrue(b.marks().isEmpty(), "$item: not marked")
            assertEquals("", b.start(n, "notes").start(), "$item: the empty start")
            // The save reads no secret: the notes stay unreadable and are still kept as stored.
            b.save(n, b.nameOf(item), emptyMap())
            assertEquals(listOf<String?>(item), b.api.saves, "$item: saved")
            b.api.unread -= SecretField.NOTES
            assertEquals(before, b.view(item), "$item: the notes stand")
            b.crashes.none()
        }
        // A shown password handed out and sent back as shown: saved as it is, unchanged.
        val b = Bed()
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        b.show(n, "password")
        val start = assertNotNull(b.start(n, "password").start(), "the shown password")
        assertEquals("k9-held-word", start)
        b.save(n, b.nameOf(b.login), mapOf("password" to start))
        assertEquals(listOf<String?>(b.login), b.api.saves, "saved")
        assertEquals(before, b.view(b.login), "the password stands")
        b.crashes.none()
    }

    /**
     * Attack: a shown secret handed out at a first ask and asked again, its second start the empty text, still taken as
     * shown, so that an empty save clears the notes or the password the person never emptied.
     */
    @Test
    fun aShownSecretAskedAgainIsKeptAndAnEmptySaveKeepsIt() {
        for ((edit, field) in listOf(EditField.NOTES to "notes", EditField.PASSWORD to "password")) {
            for (pick in if (field == "notes") 0 until 3 else 0 until 1) {
                val b = Bed()
                val item = b.kinds[pick]
                val before = b.view(item)
                b.open(item)
                val n = b.edit(item)
                b.show(n, field)
                assertNull(b.input(n, field).kept, "$item $field: shown, no longer kept")
                val tap = b.start(n, field)
                assertEquals(before[field], tap.start(), "$item $field: the first ask hands out the shown text")
                assertTrue(edit in b.marks(), "$item $field: marked")
                assertEquals("", tap.start(), "$item $field: the second ask, the empty text")
                assertNotNull(b.input(n, field).kept, "$item $field: kept again")
                b.save(n, b.nameOf(item), mapOf(field to ""))
                assertEquals(listOf<String?>(item), b.api.saves, "$item $field: saved")
                assertEquals(before, b.view(item), "$item $field: the value stands")
                b.crashes.none()
            }
        }
    }

    // ---- 6. ids, scenes, nothing held ----

    /** Attack: an id twice, a scene that no longer builds, the notes kept in the editor's hold or a row. */
    @Test
    fun idsScenesAndNothingHeld() {
        val b = Bed()
        for (item in b.kinds + b.bare) {
            b.open(item)
            val n = b.edit(item)
            if (item != b.bare) b.show(n, "notes")
            b.start(n, "notes").start()
            assertEquals(b.ids().toSet().size, b.ids().size, "$item: no id twice")
            val page = assertNotNull(b.m.itemOnShow.value)
            assertFalse(page.toString().contains("k9-two"), "$item: the page's hold")
            assertFalse(assertNotNull(page.editor).toString().contains("k9-two"), "$item: the editor's hold")
            assertTrue(b.rows().none { it.toString().contains("k9-two") }, "$item: no row")
            assertIs<IphoneRow.Back>(b.row("$EDIT$n.back")).tap.press(emptyMap())
            assertEquals(b.ids().toSet().size, b.ids().size, "$item with the question: no id twice")
            assertIs<IphoneRow.Ask>(b.row("$EDIT$n.leave.ask")).yes.tap.press(emptyMap())
        }
        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            assertTrue(IphoneScreens(m, c.scope, {}).rows.rows.isNotEmpty(), "$scene builds")
            c.none()
        }
        b.crashes.none()
    }

    // ---- 7. a line break at each end ----

    /** Attack: the notes trimmed at the start, at the save or in the engine's read-back. */
    @Test
    fun notesThatBeginAndEndWithALineBreakStandAsTheyAre() {
        val text = "\nk9-edge-one\nk9-edge-two\n"
        val b = Bed()
        val item = b.fake().seedNote(b.v, "Edges", text)
        b.seen()
        assertEquals(text, b.fake().revealSecret(item, SecretField.NOTES), "the bed: stored with both breaks")
        val before = b.view(item)
        b.open(item)
        val n = b.edit(item)
        b.show(n, "notes")
        val start = b.start(n, "notes").start()
        assertEquals(text, start, "the start, character for character")
        b.save(n, "Edges", mapOf("notes" to assertNotNull(start)))
        assertEquals(listOf<String?>(item), b.api.saves, "saved")
        assertEquals(before, b.view(item), "stored unchanged")
        assertEquals(text, b.fake().revealSecret(item, SecretField.NOTES))
        b.crashes.none()
    }
}
