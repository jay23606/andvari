package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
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
 * A card's six fields in the iPhone's item editor: drawn after the name in Android's order, each starting with the
 * card's present value read at the ask (the month and the year as stored), and saved so that a field whose start this
 * editor never handed out is never saved empty over a value.
 */
class IphoneItemCardFieldsTest {
    /**
     * The fake with its ask, counting the card saves asked of its content and not reading the secret fields of [unread]:
     * the ask answers nothing for them, as the content's own read does.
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

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveCard(itemId, input, vaultId)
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
        val card: String
        val bare: String
        val odd: String
        val raw: String
        val login: String
        val note: String

        init {
            val f = fake()
            card = f.seed(
                v,
                ItemDoc(
                    type = "card", name = "Visa", notes = NOTES, favorite = true,
                    card = CardData(cardholderName = HOLDER, number = NUMBER, expMonth = "07", expYear = "2031", securityCode = CODE, postalCode = POSTAL),
                ),
            )
            bare = f.seed(v, ItemDoc(type = "card", name = "Blank", card = CardData()))
            odd = f.seed(v, ItemDoc(type = "card", name = "Odd"))
            // A month and a year stored as typed long ago: the editor shows them as stored.
            raw = f.seed(v, ItemDoc(type = "card", name = "Raw", card = CardData(number = "4000056655665556", expMonth = "7", expYear = "31")))
            login = f.seedLogin(v, "Bank", "rowan-k", "k10-held-word", "https://bank.example")
            note = f.seedNote(v, "Plans", "k10-note-text")
            // These cases are of the card's fields, not of the ask (IphoneOneRoadTest has those): it is off.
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
        fun marks(): Set<EditField> = assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").handedOut.toSet()

        /** Every start of the six asked: field to the text answered. */
        fun startsOf(n: Long): Map<String, String?> = FIELDS.associateWith { start(n, it).start() }

        /** The Show press under the kept [field] of the editor [n], tapped: the stored secret comes through the ask. */
        fun show(n: Long, field: String) {
            assertIs<IphoneRow.Press>(row("$EDIT$n.$field.show")).tap.press(emptyMap())
        }

        /**
         * Every start of the six asked, each kept secret shown first (its Show, then its start, before the next press):
         * field to the text answered.
         */
        fun shownStartsOf(n: Long): Map<String, String?> = FIELDS.associateWith {
            if (it in SECRETS) show(n, it)
            start(n, it).start()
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

        /** The card's six values and its notes, its secrets read from the engine, and every other value but its name, time and card part. */
        fun view(item: String): Map<String, Any?> {
            val f = fake()
            val d = assertNotNull(f.itemDetail(item), "the bed: the item stands")
            val c = d.card
            return mapOf(
                "cardholder" to c?.cardholder.orEmpty(),
                "cardNumber" to f.revealSecret(item, SecretField.CARD_NUMBER).orEmpty(),
                "expMonth" to c?.expMonth.orEmpty(),
                "expYear" to c?.expYear.orEmpty(),
                "cardCode" to f.revealSecret(item, SecretField.CARD_CODE).orEmpty(),
                "postalCode" to c?.postalCode.orEmpty(),
                "notes" to f.revealSecret(item, SecretField.NOTES).orEmpty(),
                "rest" to d.copy(name = "", updatedAt = 0L, card = null),
            )
        }

        /** The whole detail of [item] but its id and time. */
        fun whole(item: String): ItemDetail = assertNotNull(fake().itemDetail(item), "the bed: the item stands").copy(itemId = "", updatedAt = 0L)

        /** The card's six values and its notes as texts. */
        fun present(item: String): Map<String, String> = view(item).filterKeys { it != "rest" }.mapValues { it.value as String }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val HOLDER = "Rowan Kestrel-k10"
        const val NUMBER = "4111111111111111"
        const val CODE = "4321"
        const val POSTAL = "K10 2AB"
        const val NOTES = "k10-card-notes"
        val FIELDS = listOf("cardholder", "cardNumber", "expMonth", "expYear", "cardCode", "postalCode")
        val MARKS = listOf(EditField.CARDHOLDER, EditField.CARD_NUMBER, EditField.EXP_MONTH, EditField.EXP_YEAR, EditField.CARD_CODE, EditField.POSTAL_CODE)

        /** The card's secret fields: started empty and kept, never read but through their Show press. */
        val SECRETS = setOf("cardNumber", "cardCode")

        /** A new value for each field, in the form the engine stores. */
        val CHANGED = mapOf(
            "cardholder" to "Rowan Quill-k10",
            "cardNumber" to "5555555555554444",
            "expMonth" to "11",
            "expYear" to "2033",
            "cardCode" to "987",
            "postalCode" to "K10 9ZZ",
        )

        fun cardInput(values: Map<String, String>): CardInput = CardInput(
            "Visa",
            values.getValue("cardholder"),
            values.getValue("cardNumber"),
            values.getValue("expMonth"),
            values.getValue("expYear"),
            values.getValue("cardCode"),
            values.getValue("postalCode"),
            values.getValue("notes"),
            true,
        )
    }

    // ---- 1. drawn ----

    /** Attack: a field missing, out of order, echoed, a secret drawn shown or learned, a field on a login or a note, a field sent as needed. */
    @Test
    fun drawnForACardOnly() {
        val b = Bed()
        b.open(b.card)
        val n = b.edit(b.card)
        val ids = b.ids()
        val at = ids.indexOf("$EDIT$n.name")
        assertTrue(at > 0, "the name stands")
        // A kept secret (this card holds a number, a code and notes) has its Show press directly under it.
        val drawn = FIELDS.flatMap { if (it in SECRETS) listOf("$EDIT$n.$it", "$EDIT$n.$it.show") else listOf("$EDIT$n.$it") }
        assertEquals(drawn, ids.subList(at + 1, at + 9), "the six directly after the name")
        assertEquals(listOf("$EDIT$n.notes", "$EDIT$n.notes.show"), ids.subList(at + 9, at + 11), "the notes and their Show press after the six")
        for (field in FIELDS) {
            assertEquals(field in SECRETS, b.input(n, field).kept != null, "$field: kept only where a secret is stored")
        }
        val kinds = listOf(IphoneInputKind.NAME, IphoneInputKind.NO_LEARN, IphoneInputKind.NUMBER, IphoneInputKind.NUMBER, IphoneInputKind.NO_LEARN, IphoneInputKind.PLAIN)
        val labels = listOf(
            IphonePlaceholder.ITEM_CARDHOLDER, IphonePlaceholder.ITEM_CARD_NUMBER, IphonePlaceholder.ITEM_EXP_MONTH,
            IphonePlaceholder.ITEM_EXP_YEAR, IphonePlaceholder.ITEM_CARD_CODE, IphonePlaceholder.ITEM_POSTAL_CODE,
        )
        for ((i, field) in FIELDS.withIndex()) {
            val input = b.input(n, field)
            assertEquals(kinds[i], input.kind, field)
            assertEquals(labels[i], assertIs<IphoneText.Ph>(input.label).placeholder, field)
            assertEquals(field == "cardNumber" || field == "cardCode", input.eye, "$field: the eye")
            assertFalse(input.echo, "$field: not echoed")
            assertFalse(input.strength, "$field: no strength")
            assertFalse(input.lines, "$field: one line")
            assertNotNull(input.start, "$field: a start")
        }
        val p = assertIs<IphoneRow.Press>(b.row("$EDIT$n.save"))
        assertEquals(listOf("$EDIT$n.name"), p.sends)
        assertEquals((FIELDS + "notes").map { "$EDIT$n.$it" }, p.mayBeEmpty)
        b.leave(n)
        for (item in listOf(b.login, b.note)) {
            b.open(item)
            val k = b.edit(item)
            assertTrue(b.ids().none { id -> FIELDS.any { id == "$EDIT$k.$it" } }, "$item: none of the six")
            val q = assertIs<IphoneRow.Press>(b.row("$EDIT$k.save"))
            assertTrue(q.mayBeEmpty.none { id -> FIELDS.any { id == "$EDIT$k.$it" } }, "$item: none of the six may be empty")
            b.leave(k)
        }
        b.crashes.none()
    }

    // ---- 2. the starts ----

    /**
     * Attack: a start read at the build, a secret read at the editor's opening rather than at its Show, the month or the
     * year split again from the expiry, a filled value for an empty field, a start answered after leaving or in another
     * editor.
     */
    @Test
    fun startsAnswerThePresentValueAtTheAsk() {
        val b = Bed()
        b.open(b.card)
        val n = b.edit(b.card)
        val taps = FIELDS.associateWith { b.start(n, it) }
        // Kept: each secret starts as the empty text, nothing of it read.
        for (field in SECRETS) assertEquals("", taps.getValue(field).start(), "$field: kept, the empty start")
        // Changed after the list was built: the ask reads the new value; a secret's Show reads the new secret.
        b.crashes.scope.launch { b.fake().saveCard(b.card, cardInput(CHANGED + ("notes" to NOTES)), b.v) }
        val answered = FIELDS.associateWith {
            if (it in SECRETS) b.show(n, it)
            taps.getValue(it).start()
        }
        assertEquals(CHANGED, answered, "each the present value")
        assertEquals(MARKS.toSet(), b.marks(), "each marked as handed out")

        b.open(b.raw)
        val r = b.edit(b.raw)
        assertEquals("7", b.start(r, "expMonth").start(), "the month as stored")
        assertEquals("31", b.start(r, "expYear").start(), "the year as stored")

        b.open(b.bare)
        val k = b.edit(b.bare)
        assertTrue(b.ids().none { it.startsWith("$EDIT$k.") && it.endsWith(".show") }, "a card with only a name: nothing kept, no Show press")
        assertEquals(FIELDS.associateWith { "" }, b.startsOf(k), "a card with only a name: every start empty")
        assertEquals(MARKS.toSet(), b.marks(), "the empty starts are handed out")

        // After the leaving yes and in a later editor, a kept start answers null.
        val kept = FIELDS.associateWith { b.start(k, it) }
        b.leave(k)
        assertTrue(kept.values.all { it.start() == null }, "after leaving")
        val k2 = b.edit(b.bare)
        assertTrue(kept.values.all { it.start() == null }, "in a later editor")
        assertTrue(b.marks().isEmpty(), "a new editor starts with no mark")
        b.leave(k2)

        // A card whose detail has no card part: every start null, no mark, and its save saves nothing.
        b.open(b.odd)
        val o = b.edit(b.odd)
        assertEquals(FIELDS.associateWith { null }, b.startsOf(o), "no card part: null")
        assertTrue(b.marks().isEmpty(), "no card part: no mark")
        b.save(o, "Odd", emptyMap())
        assertTrue(b.api.saves.isEmpty(), "no card part: nothing saved")
        b.crashes.none()
    }

    // ---- 3. nothing changed, nothing lost ----

    /** Attack: a value dropped, a secret blanked, the month or the year rewritten, a change reaching another field. */
    @Test
    fun sentBackAsTypedChangesOnlyWhatChanged() {
        val b = Bed()
        val before = b.view(b.card)
        b.open(b.card)
        val n = b.edit(b.card)
        val typed = (FIELDS + "notes").associateWith { assertNotNull(b.start(n, it).start(), it) }
        b.save(n, "Visa", typed)
        assertEquals(listOf<String?>(b.card), b.api.saves, "saved once")
        assertEquals(before, b.view(b.card), "every value as before")

        // The number with spaces and a month of one digit, as a person types them; the engine stores them its way.
        val sent = CHANGED + ("cardNumber" to "5555 5555 5555 4444") + ("expMonth" to "9")
        val stored = CHANGED + ("expMonth" to "09")
        for (field in FIELDS) {
            val c = Bed()
            val was = c.view(c.card)
            c.open(c.card)
            val k = c.edit(c.card)
            val answers = (FIELDS + "notes").associateWith { assertNotNull(c.start(k, it).start(), it) }
            c.save(k, "Visa", answers + (field to sent.getValue(field)))
            assertEquals(listOf<String?>(c.card), c.api.saves, "$field: saved")
            assertEquals(was + (field to stored.getValue(field)), c.view(c.card), "$field alone changes")

            // Held against the engine's own save of the same values.
            val e = Bed()
            val own = e.present(e.card) + (field to sent.getValue(field))
            e.crashes.scope.launch { assertIs<ActionResult.Ok>(e.fake().saveCard(e.card, cardInput(own), e.v)) }
            assertEquals(e.whole(e.card), c.whole(c.card), "$field: as the engine's own save stores it")
            c.crashes.none()
            e.crashes.none()
        }
        b.crashes.none()
    }

    // ---- 4. never saw it, never lost it ----

    /**
     * Attack: an empty text saved over a value whose start was never handed out; a kept secret asked (its empty start
     * handed out) and saved empty over the secret; asked (each secret shown) and emptied not saved; typed and never
     * asked dropped.
     */
    @Test
    fun fieldsNeverStartedAreNeverSavedEmpty() {
        // Never asked, sent empty: every value stands.
        val b = Bed()
        val before = b.view(b.card)
        b.open(b.card)
        val n = b.edit(b.card)
        b.save(n, "Visa", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(b.card), b.api.saves, "saved")
        assertEquals(before, b.view(b.card), "every value stands")
        b.crashes.none()

        // Asked with the secrets kept (their empty starts handed out), sent back empty: the four plain fields are gone,
        // the number, the code and the notes stand.
        val e = Bed()
        val stood = e.view(e.card)
        e.open(e.card)
        val ke = e.edit(e.card)
        val keptStarts = e.startsOf(ke)
        assertEquals(SECRETS.associateWith { "" }, keptStarts.filterKeys { it in SECRETS }, "the bed: the secrets start kept")
        assertEquals(MARKS.toSet(), e.marks(), "the bed: every start handed out")
        e.save(ke, "Visa", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(e.card), e.api.saves, "saved")
        val after = e.view(e.card)
        assertEquals(FIELDS.filter { it !in SECRETS }.associateWith { "" }, after.filterKeys { it in FIELDS && it !in SECRETS }, "the four plain fields gone")
        assertEquals(stood.filterKeys { it in SECRETS || it == "notes" }, after.filterKeys { it in SECRETS || it == "notes" }, "kept secrets stand")
        e.crashes.none()

        // Asked (each secret shown first), sent back empty: the six are gone, the name and the notes stand.
        val c = Bed()
        val was = c.view(c.card)
        c.open(c.card)
        val k = c.edit(c.card)
        assertTrue(c.shownStartsOf(k).values.all { !it.isNullOrEmpty() }, "the bed: every start filled")
        c.save(k, "Visa", FIELDS.associateWith { "" })
        assertEquals(listOf<String?>(c.card), c.api.saves, "saved")
        val now = c.view(c.card)
        assertEquals(FIELDS.associateWith { "" }, now.filterKeys { it in FIELDS }, "the six gone")
        assertEquals(was["notes"], now["notes"], "the notes stand")
        assertEquals("Visa", assertNotNull(c.fake().itemDetail(c.card)).name, "the name stands")
        c.crashes.none()

        // One field typed, its start never asked: that text is saved, the others stand.
        for (field in FIELDS) {
            val d = Bed()
            val held = d.view(d.card)
            d.open(d.card)
            val j = d.edit(d.card)
            d.save(j, "Visa", FIELDS.associateWith { "" } + (field to CHANGED.getValue(field)))
            assertEquals(listOf<String?>(d.card), d.api.saves, "$field: saved")
            assertEquals(held + (field to CHANGED.getValue(field)), d.view(d.card), "$field: the typed text, the others stand")
            d.crashes.none()
        }
    }

    // ---- 5. a number or a code the ask cannot answer ----

    /**
     * Attack: a Show the ask cannot answer leaving the field unkept or marked, so that an empty save blanks the secret;
     * the save reading a secret again (it reads none: an unreadable secret is kept as stored); a shown secret handed out,
     * then asked again, still treated as shown, so that an empty save blanks it.
     */
    @Test
    fun aSecretNotReadMarksNothingAndIsReadAnewAtTheSave() {
        val secrets = listOf(Triple("cardNumber", SecretField.CARD_NUMBER, EditField.CARD_NUMBER), Triple("cardCode", SecretField.CARD_CODE, EditField.CARD_CODE))
        for ((field, secret, mark) in secrets) {
            for (readableAtSave in listOf(true, false)) {
                val b = Bed()
                val before = b.view(b.card)
                b.open(b.card)
                val n = b.edit(b.card)
                b.api.unread += secret
                b.show(n, field)
                assertNotNull(b.input(n, field).kept, "$field: a Show not answered: still kept")
                assertTrue(b.ids().contains("$EDIT$n.$field.show"), "$field: its Show press stands")
                assertFalse(mark in b.marks(), "$field: not marked")
                assertEquals("", b.start(n, field).start(), "$field: the empty start, kept")
                if (readableAtSave) b.api.unread -= secret
                // The save reads no secret: readable or not, the kept secret is written back as stored.
                b.save(n, "Visa", emptyMap())
                assertEquals(listOf<String?>(b.card), b.api.saves, "$field: saved")
                assertNull(b.m.itemOnShow.value?.editor, "$field: the editor closed")
                b.api.unread -= secret
                assertEquals(before, b.view(b.card), "$field: the value stands")
                b.crashes.none()
            }

            // Shown and handed out at a first ask, asked again: kept again, so an empty save keeps the value.
            val c = Bed()
            val was = c.view(c.card)
            c.open(c.card)
            val k = c.edit(c.card)
            c.show(k, field)
            val tap = c.start(k, field)
            assertEquals(was[field], tap.start(), "$field: the first ask, the shown secret")
            assertTrue(mark in c.marks(), "$field: marked")
            assertEquals("", tap.start(), "$field: the second ask, kept again")
            assertNotNull(c.input(k, field).kept, "$field: drawn kept again")
            c.save(k, "Visa", emptyMap())
            assertEquals(listOf<String?>(c.card), c.api.saves, "$field: saved")
            assertEquals(was, c.view(c.card), "$field: the value stands")
            c.crashes.none()
        }
    }

    // ---- 6. ids, scenes, nothing held ----

    /** Attack: an id twice, a scene that no longer builds, a field's text kept in the editor's hold, the page's hold or a row. */
    @Test
    fun idsScenesAndNothingHeld() {
        val b = Bed()
        // What the page and the editor hold and what the rows show, read field by field: a class's default text is its
        // name and a hash, which says nothing of what it holds, and a hash of hex digits can hold a field's digits by
        // chance.
        fun pageHolds(page: IphoneTrustModel.ItemOnShow): List<String> =
            page.shown.values + page.versionShown.values + listOfNotNull(page.copied, page.deleteSaid, page.historySaid, page.moveSaid, page.passkeySaid)
        fun rowWords(): List<String> = textsOf(b.rows()) + b.rows().map { it.id }
        for (item in listOf(b.card, b.bare, b.odd, b.raw, b.login, b.note)) {
            b.open(item)
            if (item == b.card) {
                // The control: a number the page shows is found by the same reads, so their finding nothing below
                // means nothing is held, not that nothing is read.
                b.actions.showSecret(item, SecretField.CARD_NUMBER)
                val showing = assertNotNull(b.m.itemOnShow.value)
                assertTrue(pageHolds(showing).any { it.contains(NUMBER) }, "the control: the page's hold shows the number")
                assertTrue(rowWords().any { it.contains(NUMBER) }, "the control: a row shows the number")
            }
            val n = b.edit(item)
            if (item == b.card) {
                // Each secret through its Show: after its start answered it, no hold keeps it.
                assertEquals(listOf(HOLDER, NUMBER, "07", "2031", CODE, POSTAL), b.shownStartsOf(n).let { s -> FIELDS.map { s[it] } }, "the bed: every start")
                val page = assertNotNull(b.m.itemOnShow.value)
                val editor = assertNotNull(page.editor)
                val editorHolds = listOfNotNull(editor.said, editor.generated.text)
                val rows = rowWords()
                for (text in listOf(HOLDER, NUMBER, CODE, POSTAL)) {
                    assertTrue(pageHolds(page).none { it.contains(text) }, "the page's hold")
                    assertTrue(editorHolds.none { it.contains(text) }, "the editor's hold")
                    assertTrue(rows.none { it.contains(text) }, "no row's words or id: $rows")
                }
            }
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
        b.crashes.none()
    }

    // ---- a month with no year ----

    /** Attack: a start taken from the shown expiry, a year filled in, a month and year changed by a save that sent them back. */
    @Test
    fun aStoredMonthWithNoYear() {
        val b = Bed()
        val month = b.fake().seed(b.v, ItemDoc(type = "card", name = "Monthly", card = CardData(number = "4000056655665556", expMonth = "09")))
        b.seen()
        val before = b.view(month)
        assertEquals("09", before["expMonth"], "the bed: a stored month")
        assertEquals("", before["expYear"], "the bed: no year")
        b.open(month)
        val n = b.edit(month)
        val starts = b.startsOf(n)
        assertEquals("09", starts["expMonth"], "the month's start: the stored month")
        assertEquals("", starts["expYear"], "the year's start: the empty text")
        b.save(n, "Monthly", starts.mapValues { assertNotNull(it.value) })
        assertNull(b.m.itemOnShow.value?.editor, "saved")
        val after = b.view(month)
        assertEquals("09", after["expMonth"], "the month as stored")
        assertEquals("", after["expYear"], "the year as stored")
        assertEquals(before, after, "every value as stored")
        b.crashes.none()
    }
}

/** Every text [rows] show, as shown (as IphoneItemHiddenFieldsTest reads them). */
private fun textsOf(rows: List<IphoneRow>): List<String> = rows.flatMap { r ->
    when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title.shown(), it.detail?.shown()) }
        is IphoneRow.Field -> listOf(r.label.shown(), r.value.shown())
        else -> emptyList()
    }
}
