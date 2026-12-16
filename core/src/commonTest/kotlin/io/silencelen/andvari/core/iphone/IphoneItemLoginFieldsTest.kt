package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.iphone.IphoneTrustModel.EditField
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login's four fields in the iPhone's item editor: drawn after the name as Android draws them, each starting with the
 * item's value read at the ask, and saved so that a field whose start this editor never handed out is never saved empty
 * over a value.
 */
class IphoneItemLoginFieldsTest {
    /**
     * The fake with its ask, counting the saves asked of its content and every direct read of a secret from it ([reads]),
     * and not reading the secret fields of [unread].
     */
    private class Reading(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val saves = ArrayList<String?>()
        val reads = ArrayList<SecretField>()
        val unread = HashSet<SecretField>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                reads += field
                return if (field in unread) null else inner.revealSecret(itemId, field)
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                saves += itemId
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
            // The one-time secret is seeded in the form the engine stores at a save.
            login = f.seed(
                v,
                ItemDoc(
                    type = "login", name = "Bank", notes = "k8-login-notes", favorite = true,
                    login = LoginData("rowan-k", "k8-held-word", listOf("https://bank.example", "https://login.bank.example"), totp = "otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP"),
                ),
            )
            bare = f.seed(v, ItemDoc(type = "login", name = "Bare", login = LoginData(null, null, emptyList())))
            card = f.seedCard(v, "Visa", "4111111111111111", "07", "2031")
            note = f.seedNote(v, "Plans", "k8-note-text")
            // These cases are of the editor's fields, not of the ask (IphoneOneRoadTest has those): it is off.
            api.fake.askOff()
            seen()
        }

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

        /** The Show press under the kept [field] of the editor [n], tapped: the stored secret comes through the ask. */
        fun show(n: Long, field: String) {
            assertIs<IphoneRow.Press>(row("$EDIT$n.$field.show")).tap.press(emptyMap())
        }

        /** Every start of the editor [n] asked: field to the text answered. */
        fun startsOf(n: Long): Map<String, String?> = FIELDS.associateWith { start(n, it).start() }

        /** The save press of the editor [n] tapped with [typed] (field to text); the notes, not named, are sent empty. */
        fun save(n: Long, name: String, typed: Map<String, String>) {
            val p = assertIs<IphoneRow.Press>(row("$EDIT$n.save"))
            p.tap.press(mapOf("$EDIT$n.name" to name, "$EDIT$n.notes" to "") + typed.mapKeys { "$EDIT$n.${it.key}" })
        }

        fun leave(n: Long) {
            assertIs<IphoneRow.Back>(row("$EDIT$n.back")).tap.press(emptyMap())
            assertIs<IphoneRow.Ask>(row("$EDIT$n.leave.ask")).yes.tap.press(emptyMap())
            assertNull(m.itemOnShow.value?.editor, "the bed: the editor closed")
        }

        /** The item's four values and every other value but its name and time, its secrets read from the engine. */
        fun view(item: String): Map<String, Any?> {
            val f = fake()
            val d = assertNotNull(f.itemDetail(item), "the bed: the item stands")
            return mapOf(
                "username" to d.username.orEmpty(),
                "password" to f.revealSecret(item, SecretField.PASSWORD).orEmpty(),
                "address" to d.uris.firstOrNull().orEmpty(),
                "others" to d.uris.drop(1),
                "totp" to f.revealSecret(item, SecretField.TOTP_SECRET).orEmpty(),
                "notes" to f.revealSecret(item, SecretField.NOTES),
                "rest" to d.copy(name = "", updatedAt = 0L, username = null, uris = emptyList(), hasPassword = false, hasTotp = false),
            )
        }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        val FIELDS = listOf("username", "password", "address", "totp")
        /** The login's secret fields: started empty and kept, never read. */
        val SECRETS = setOf("password", "totp")
    }

    // ---- 1. drawn ----

    /** Attack: a field missing, out of order, echoed, a secret drawn shown or learned, a field on a card or a note, a field sent as needed. */
    @Test
    fun drawnForALoginOnly() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        val ids = b.ids()
        val at = ids.indexOf("$EDIT$n.name")
        // A kept secret (this login holds a password, a one-time key and notes) has its Show press directly under it;
        // the Generate press stands under the password's.
        val drawn = FIELDS.flatMap {
            when (it) {
                "password" -> listOf("$EDIT$n.$it", "$EDIT$n.$it.show", "$EDIT$n.generate")
                "totp" -> listOf("$EDIT$n.$it", "$EDIT$n.$it.show")
                else -> listOf("$EDIT$n.$it")
            }
        }
        assertEquals(drawn, ids.subList(at + 1, at + 8), "the four directly after the name")
        assertEquals(listOf("$EDIT$n.notes", "$EDIT$n.notes.show"), ids.subList(at + 8, at + 10), "the notes and their Show press after the four")
        assertEquals(ids.first { it == "$EDIT$n.save" || it.startsWith("${IphoneItemEditRows.EDITOR}.$n.") }, ids[at + 10], "the files, or else the save, directly after the notes")
        val kinds = listOf(IphoneInputKind.USERNAME, IphoneInputKind.NO_LEARN, IphoneInputKind.ADDRESS, IphoneInputKind.NO_LEARN)
        val labels = listOf(IphonePlaceholder.ITEM_USERNAME, IphonePlaceholder.ITEM_PASSWORD, IphonePlaceholder.ITEM_ADDRESS, IphonePlaceholder.ITEM_TOTP)
        for ((i, field) in FIELDS.withIndex()) {
            val input = b.input(n, field)
            assertEquals(kinds[i], input.kind, field)
            assertEquals(labels[i], assertIs<IphoneText.Ph>(input.label).placeholder, field)
            assertEquals(field == "password" || field == "totp", input.eye, "$field: the eye")
            assertFalse(input.echo, "$field: not echoed")
            assertFalse(input.strength, "$field: no strength")
            assertNotNull(input.start, "$field: a start")
        }
        val p = assertIs<IphoneRow.Press>(b.row("$EDIT$n.save"))
        assertEquals(listOf("$EDIT$n.name"), p.sends)
        assertEquals((FIELDS + "notes").map { "$EDIT$n.$it" }, p.mayBeEmpty)
        b.leave(n)
        for (item in listOf(b.card, b.note)) {
            b.open(item)
            val k = b.edit(item)
            assertTrue(b.ids().none { id -> FIELDS.any { id == "$EDIT$k.$it" } }, "$item: none of the four")
            val q = assertIs<IphoneRow.Press>(b.row("$EDIT$k.save"))
            assertEquals(listOf("$EDIT$k.name"), q.sends)
            assertTrue(q.mayBeEmpty.none { id -> FIELDS.any { id == "$EDIT$k.$it" } }, "$item: none of the four may be empty")
            assertEquals("$EDIT$k.notes", q.mayBeEmpty.last(), "$item: the notes may be empty")
            b.leave(k)
        }
        b.crashes.none()
    }

    // ---- 2. the starts ----

    /** Attack: a start read at the build, a filled value for an empty field, a start answered after leaving, in another editor or after a lock. */
    @Test
    fun startsAnswerThePresentValueAtTheAsk() {
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        val taps = FIELDS.associateWith { b.start(n, it) }
        // Changed after the list was built: the ask reads the new value.
        b.crashes.scope.launch { b.fake().saveLogin(b.login, LoginInput("Bank", "rowan-later", "k8-later-word", listOf("https://later.example"), "k8-login-notes", "", true), b.v) }
        assertEquals("rowan-later", taps.getValue("username").start())
        // A secret starts empty and kept: nothing of it is read, so the new value is not either.
        assertEquals("", taps.getValue("password").start(), "the password starts empty, kept")
        assertNotNull(b.input(n, "password").kept, "and is drawn kept")
        assertEquals("https://later.example", taps.getValue("address").start())
        assertEquals("", taps.getValue("totp").start(), "no key: the empty text")
        val editor = assertNotNull(b.m.itemOnShow.value?.editor)
        assertEquals(setOf(EditField.USERNAME, EditField.PASSWORD, EditField.ADDRESS, EditField.TOTP), editor.handedOut.toSet(), "each marked as handed out")

        b.open(b.bare)
        val k = b.edit(b.bare)
        assertEquals(FIELDS.associateWith { "" }, b.startsOf(k), "an empty login: every start empty")

        // After the leaving yes, in a later editor and after a lock, a kept start answers null.
        val kept = FIELDS.associateWith { b.start(k, it) }
        b.leave(k)
        assertTrue(kept.values.all { it.start() == null }, "after leaving")
        val k2 = b.edit(b.bare)
        assertTrue(kept.values.all { it.start() == null }, "in a later editor")
        assertTrue(assertNotNull(b.m.itemOnShow.value?.editor).handedOut.isEmpty(), "a new editor starts with no mark")
        val kept2 = FIELDS.associateWith { b.start(k2, it) }
        assertIs<IphoneRow.Press>(b.row(IphoneVaultRows.LOCK)).tap.press(emptyMap())
        b.seen()
        assertTrue(kept2.values.all { it.start() == null }, "after a lock")
        b.crashes.none()
    }

    // ---- 3. nothing changed, nothing lost ----

    /** Attack: a value dropped, a secret blanked, the second address lost, a change reaching another field. */
    @Test
    fun sentBackAsTypedChangesOnlyWhatChanged() {
        val b = Bed()
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        val typed = b.startsOf(n).mapValues { assertNotNull(it.value) }
        b.save(n, "Bank", typed)
        assertEquals(listOf<String?>(b.login), b.api.saves, "saved once")
        assertEquals(before, b.view(b.login), "every value as before")
        assertEquals(2, b.fake().itemDetail(b.login)?.uris?.size, "both addresses")

        val changed = mapOf("username" to "rowan-new", "password" to "k8-new-word", "address" to "https://new.example", "totp" to "otpauth://totp/andvari?secret=KRSXG5CTMVRXEZLU")
        for (field in FIELDS) {
            val c = Bed()
            val was = c.view(c.login)
            c.open(c.login)
            val k = c.edit(c.login)
            val sent = c.startsOf(k).mapValues { assertNotNull(it.value) } + (field to changed.getValue(field))
            c.save(k, "Bank", sent)
            assertEquals(was + (field to changed.getValue(field)), c.view(c.login), "$field alone changes")
        }

        for (field in FIELDS) {
            val c = Bed()
            val was = c.view(c.login)
            c.open(c.login)
            val k = c.edit(c.login)
            val sent = c.startsOf(k).mapValues { assertNotNull(it.value) } + (field to "")
            c.save(k, "Bank", sent)
            assertEquals(listOf<String?>(c.login), c.api.saves, "$field: saved")
            val now = c.view(c.login)
            val moved = if (field == "address") listOf("address", "others", "rest") else listOf(field, "rest")
            assertEquals(was - moved, now - moved, "$field: the others stand")
            if (field == "address") {
                assertEquals(listOf("https://login.bank.example"), c.fake().itemDetail(c.login)?.uris?.filter { it.isNotEmpty() }, "the first gone, the second stands")
            } else if (field in SECRETS) {
                // Never shown, an empty secret field keeps the stored secret: its start was the empty text, so an empty
                // text cannot tell a clearing from a field never touched. After a Show the empty text DOES clear
                // (aShownSecretSentEmptyIsGone).
                assertEquals(was[field], now[field], "$field: kept")
            } else {
                assertEquals("", now[field], "$field: gone")
            }
        }
        b.crashes.none()
    }

    /** Attack: a shown and handed-out password or one-time key sent back empty and kept anyway, or another value moved. */
    @Test
    fun aShownSecretSentEmptyIsGone() {
        for (field in SECRETS) {
            val c = Bed()
            val was = c.view(c.login)
            c.open(c.login)
            val k = c.edit(c.login)
            c.show(k, field)
            assertNull(c.input(k, field).kept, "$field: shown, no longer kept")
            assertEquals(was[field], c.start(k, field).start(), "$field: the stored secret handed out at the ask after the Show")
            val edit = if (field == "totp") EditField.TOTP else EditField.PASSWORD
            assertTrue(edit in assertNotNull(c.m.itemOnShow.value?.editor).handedOut, "$field: marked")
            val sent = (FIELDS - field).associateWith { assertNotNull(c.start(k, it).start()) } + (field to "")
            c.save(k, "Bank", sent)
            assertEquals(listOf<String?>(c.login), c.api.saves, "$field: saved")
            val now = c.view(c.login)
            assertEquals("", now[field], "$field: gone")
            assertEquals(was - listOf(field, "rest"), now - listOf(field, "rest"), "$field: the others stand")
            c.crashes.none()
        }
    }

    // ---- 4. never saw it, never lost it ----

    /** Attack: an empty text saved over a value whose start this editor never handed out. */
    @Test
    fun aFieldNeverStartedIsNeverSavedEmpty() {
        val b = Bed()
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        b.save(n, "Bank", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(b.login), b.api.saves, "saved")
        assertEquals(before, b.view(b.login), "every value stands")

        for (field in FIELDS) {
            val c = Bed()
            val was = c.view(c.login)
            c.open(c.login)
            val k = c.edit(c.login)
            // A one-time key the engine takes: an address of its own form.
            val text = if (field == "totp") "otpauth://totp/andvari?secret=KRSXG5CTMVRXEZLU" else "k8-typed-$field"
            c.save(k, "Bank", FIELDS.associateWith { "" } + (field to text))
            assertEquals(listOf<String?>(c.login), c.api.saves, "$field: saved")
            assertEquals(was + (field to text), c.view(c.login), "$field: that text alone saved")
        }
        b.crashes.none()
    }

    // ---- 5. a secret is never read, at the ask or at the save ----

    /**
     * Attack: a secret read to start its field or to save it back. With every secret unreadable, the editor still
     * starts each empty and kept, and an untouched save keeps every stored value: nothing of a secret is ever read.
     */
    @Test
    fun aSecretIsNeverReadAtTheAskNorAtTheSave() {
        val b = Bed()
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        b.api.unread += setOf(SecretField.PASSWORD, SecretField.TOTP_SECRET, SecretField.NOTES)
        b.api.reads.clear()
        assertEquals("", b.start(n, "password").start(), "the password: empty, never read")
        assertEquals("", b.start(n, "totp").start(), "the key: empty, never read")
        assertEquals(emptyList(), b.api.reads, "no secret read from the content at the ask")
        b.save(n, "Bank", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(b.login), b.api.saves, "saved")
        assertEquals(emptyList(), b.api.reads, "no secret read from the content at the save")
        assertEquals(before, b.view(b.login), "every value stands, kept by the engine as stored")
        b.crashes.none()
    }

    // ---- 6. the marks of one editor never count in another ----

    /** Attack: marks kept by the item, so that a later editor's empty fields are saved over its values. */
    @Test
    fun marksBelongToOneEditor() {
        val b = Bed()
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        assertTrue(b.startsOf(n).values.all { it != null })
        b.leave(n)
        val k = b.edit(b.login)
        b.save(k, "Bank", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(b.login), b.api.saves, "saved")
        assertEquals(before, b.view(b.login), "every value stands")
        b.crashes.none()
    }

    // ---- 7. ids, scenes, the fault table, a call with a field missing ----

    /** Attack: an id twice, a scene that no longer builds, the save's fault row gone, a handed-out field missing from a call. */
    @Test
    fun idsScenesTheFaultTableAndAMissingField() {
        val b = Bed()
        for (item in listOf(b.login, b.bare, b.card, b.note)) {
            b.open(item)
            val n = b.edit(item)
            if (item == b.login || item == b.bare) b.startsOf(n)
            assertEquals(b.ids().toSet().size, b.ids().size, "$item: no id twice")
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
        assertEquals(1, faultRows.count { it.name == "actions.saveItem" }, "the save's row stands")

        // A call whose handed-out plain field has no entry at all: nothing is saved.
        val before = b.view(b.login)
        b.open(b.login)
        val n = b.edit(b.login)
        val starts = b.startsOf(n)
        val page = assertNotNull(b.m.itemOnShow.value)
        val answers = ArrayList<ActionResult?>()
        val sent = mapOf(EditField.PASSWORD to assertNotNull(starts["password"]), EditField.ADDRESS to assertNotNull(starts["address"]), EditField.TOTP to assertNotNull(starts["totp"]))
        b.actions.saveItem(page.itemId, page.opening, n, "Renamed", sent) { answers += it }
        assertEquals(listOf<ActionResult?>(null), answers, "nothing launched")
        assertTrue(b.api.saves.isEmpty(), "the engine is not asked")
        assertEquals(before, b.view(b.login))
        b.crashes.none()

        // A kept secret (handed out as the empty start, never shown) with no entry is kept: the save runs.
        val c = Bed()
        val held = c.view(c.login)
        c.open(c.login)
        val k = c.edit(c.login)
        val keptStarts = c.startsOf(k)
        val keptPage = assertNotNull(c.m.itemOnShow.value)
        val keptAnswers = ArrayList<ActionResult?>()
        val noPassword = mapOf(EditField.USERNAME to assertNotNull(keptStarts["username"]), EditField.ADDRESS to assertNotNull(keptStarts["address"]), EditField.TOTP to assertNotNull(keptStarts["totp"]))
        c.actions.saveItem(keptPage.itemId, keptPage.opening, k, "Renamed", noPassword) { keptAnswers += it }
        assertEquals(1, keptAnswers.size, "a kept password with no entry: one answer")
        assertNotNull(keptAnswers.single(), "a kept password with no entry: the save is launched")
        assertEquals(listOf<String?>(c.login), c.api.saves, "a kept password with no entry: saved")
        assertEquals(held, c.view(c.login), "a kept password with no entry: every value stands")
        c.crashes.none()

        // A shown and handed-out secret with no entry: nothing is saved.
        for (field in SECRETS) {
            val g = Bed()
            val stood = g.view(g.login)
            g.open(g.login)
            val h = g.edit(g.login)
            g.show(h, field)
            val shownStarts = g.startsOf(h)
            assertEquals(stood[field], shownStarts[field], "$field: the shown secret handed out")
            val shownPage = assertNotNull(g.m.itemOnShow.value)
            val shownAnswers = ArrayList<ActionResult?>()
            val edit = if (field == "totp") EditField.TOTP else EditField.PASSWORD
            val all = mapOf(
                EditField.USERNAME to "username", EditField.PASSWORD to "password", EditField.ADDRESS to "address", EditField.TOTP to "totp",
            ).mapValues { assertNotNull(shownStarts[it.value]) }
            g.actions.saveItem(shownPage.itemId, shownPage.opening, h, "Renamed", all - edit) { shownAnswers += it }
            assertEquals(listOf<ActionResult?>(null), shownAnswers, "$field: shown and missing, nothing launched")
            assertTrue(g.api.saves.isEmpty(), "$field: shown and missing, the engine is not asked")
            assertEquals(stood, g.view(g.login), "$field: every value stands")
            g.crashes.none()
        }
    }
}
