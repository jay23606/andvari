package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A new item's own fields on the iPhone: the new item's editor draws the fields of its kind as the existing item's editor
 * does, with nothing filled in, and its Save hands the engine every text exactly as typed, the empty text where nothing
 * was typed. The existing item's editor stays as it was.
 */
class IphoneItemNewFieldsTest {
    /** One save asked of the content: its kind, the item's id, the vault handed and what it was given. */
    private class Asked(val kind: String, val itemId: String?, val vaultId: String?, val login: LoginInput?, val card: CardInput?, val note: NoteInput?)

    /** The fake, counting the saves asked of its content and holding them unanswered while [holding]. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake {
        val saves = ArrayList<Asked>()
        var holding = false
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            val g = assertNotNull(gate, "the bed: a save is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            private suspend fun asked(a: Asked) {
                saves += a
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked(Asked("login", itemId, vaultId, input, null, null))
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                asked(Asked("card", itemId, vaultId, null, input, null))
                return inner.saveCard(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                asked(Asked("note", itemId, vaultId, null, null, input))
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
        val api = Counting(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID

        init {
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())

        fun add(kind: String): Long {
            tap(ADD)
            tap("$ADD.$kind")
            return assertNotNull(m.addingItem, "the bed: a new item's editor stands").number
        }

        /** The typed texts of a press of the editor [n]: the name, [given] by the field's ending, every other field empty. */
        fun typed(n: Long, name: String, given: Map<String, String>): Map<String, String> {
            val save = press("$NEW$n.save")
            val out = LinkedHashMap<String, String>()
            for (id in save.mayBeEmpty) out[id] = ""
            for ((ending, text) in given) out["$NEW$n.$ending"] = text
            out["$NEW$n.name"] = name
            return out
        }

        fun save(n: Long, name: String, given: Map<String, String> = emptyMap()) = press("$NEW$n.save").tap.press(typed(n, name, given))

        fun shared() {
            fake().addSharedVault(S1, "Team", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
            seen()
        }

        fun itemNamed(name: String): String = fake().state.items.single { it.name == name }.itemId
        fun whole(item: String): ItemDetail = assertNotNull(fake().itemDetail(item), "the bed: the item stands").copy(itemId = "", updatedAt = 0L)
        fun secret(item: String, field: SecretField): String = fake().revealSecret(item, field).orEmpty()
    }

    private companion object {
        const val ADD = "vault.add"
        const val NEW = "vault.item.new."
        const val S1 = "shared-k11-1"
        val KINDS = listOf("login", "card", "note")
        val LOGIN = listOf("username", "password", "address", "totp")
        val CARD = listOf("cardholder", "cardNumber", "expMonth", "expYear", "cardCode", "postalCode")

        /** A kind's fields after the name, the notes last. */
        fun fieldsOf(kind: String): List<String> = when (kind) {
            "login" -> LOGIN
            "card" -> CARD
            else -> emptyList()
        } + "notes"

        /** Each field's label and kind, as the existing item's editor draws them. */
        val LOOKS = mapOf(
            "username" to (IphonePlaceholder.ITEM_USERNAME to IphoneInputKind.USERNAME),
            "password" to (IphonePlaceholder.ITEM_PASSWORD to IphoneInputKind.NO_LEARN),
            "address" to (IphonePlaceholder.ITEM_ADDRESS to IphoneInputKind.ADDRESS),
            "totp" to (IphonePlaceholder.ITEM_TOTP to IphoneInputKind.NO_LEARN),
            "cardholder" to (IphonePlaceholder.ITEM_CARDHOLDER to IphoneInputKind.NAME),
            "cardNumber" to (IphonePlaceholder.ITEM_CARD_NUMBER to IphoneInputKind.NO_LEARN),
            "expMonth" to (IphonePlaceholder.ITEM_EXP_MONTH to IphoneInputKind.NUMBER),
            "expYear" to (IphonePlaceholder.ITEM_EXP_YEAR to IphoneInputKind.NUMBER),
            "cardCode" to (IphonePlaceholder.ITEM_CARD_CODE to IphoneInputKind.NO_LEARN),
            "postalCode" to (IphonePlaceholder.ITEM_POSTAL_CODE to IphoneInputKind.PLAIN),
            "notes" to (IphonePlaceholder.ITEM_NOTES to IphoneInputKind.NO_LEARN),
        )

        /** The fields drawn hidden with the eye. */
        val EYED = setOf("password", "totp", "cardNumber", "cardCode")

        /**
         * The secrets the existing items these cases seed hold, which their editor keeps (started empty, a Show press
         * directly under each): the login's password, the card's number and the note's text.
         */
        val KEPT = mapOf("login" to setOf("password"), "card" to setOf("cardNumber"), "note" to setOf("notes"))

        /** A text for every field, as a person types them. */
        val TYPED = mapOf(
            "username" to "k11-user",
            "password" to " k11 pass ",
            "address" to "https://k11.example/in",
            "totp" to "JBSWY3DPEHPK3PXP",
            "cardholder" to "Ash Fern-k11",
            "cardNumber" to "4111 1111 1111 1111",
            "expMonth" to "7",
            "expYear" to "2031",
            "cardCode" to "123",
            "postalCode" to "K11 1AA",
            "notes" to "k11 first line\nsecond line",
        )

        /** The texts a save of [kind] handed, by the field's ending, with its addresses and its favourite apart. */
        fun handed(kind: String, a: Asked): Map<String, String> = when (kind) {
            "login" -> {
                val i = assertNotNull(a.login)
                mapOf("name" to i.name, "username" to i.username, "password" to i.password, "totp" to i.totp, "notes" to i.notes)
            }
            "card" -> {
                val i = assertNotNull(a.card)
                mapOf(
                    "name" to i.name, "cardholder" to i.cardholder, "cardNumber" to i.number, "expMonth" to i.expMonth,
                    "expYear" to i.expYear, "cardCode" to i.securityCode, "postalCode" to i.postalCode, "notes" to i.notes,
                )
            }
            else -> {
                val i = assertNotNull(a.note)
                mapOf("name" to i.name, "notes" to i.text)
            }
        }

        fun favorite(a: Asked): Boolean = a.login?.favorite ?: a.card?.favorite ?: assertNotNull(a.note).favorite

        /** [texts] as the input of [kind] Android's editor builds for a new item, not a favourite. */
        fun inputOf(kind: String, name: String, texts: Map<String, String>): Any {
            fun t(k: String) = texts[k].orEmpty()
            return when (kind) {
                "login" -> LoginInput(name, t("username"), t("password"), listOf(t("address")), t("notes"), t("totp"), false)
                "card" -> CardInput(name, t("cardholder"), t("cardNumber"), t("expMonth"), t("expYear"), t("cardCode"), t("postalCode"), t("notes"), false)
                else -> NoteInput(name, t("notes"), false)
            }
        }
    }

    // ---- 1. drawn ----

    /** Attack: a field missing or out of order, the notes not last, a start on a field, a secret shown or learned, the Save's lists wrong. */
    @Test
    fun theFieldsOfEachKindAreDrawnEmpty() {
        for (withShared in listOf(false, true)) {
            val b = Bed()
            if (withShared) b.shared()
            for (kind in KINDS) {
                val n = b.add(kind)
                val id = "$NEW$n"
                val fields = fieldsOf(kind)
                val ids = b.ids().filter { it.startsWith("$id.") }
                val at = ids.indexOf("$id.name")
                // A login's Generate press stands directly under its password.
                val drawn = fields.flatMap { if (it == "password") listOf("$id.$it", "$id.generate") else listOf("$id.$it") } + "$id.save"
                assertEquals(drawn, ids.subList(at + 1, at + 1 + drawn.size), "$kind: the fields after the name, the save after them")
                for (field in fields) {
                    val input = assertIs<IphoneRow.Input>(b.row("$id.$field"), field)
                    val (label, inputKind) = LOOKS.getValue(field)
                    assertEquals(label, assertIs<IphoneText.Ph>(input.label).placeholder, "$kind $field: the label")
                    assertEquals(inputKind, input.kind, "$kind $field: the kind")
                    assertEquals(field in EYED, input.eye, "$kind $field: the eye")
                    assertEquals(field == "notes", input.lines, "$kind $field: many lines")
                    assertFalse(input.echo, "$kind $field: not echoed")
                    assertFalse(input.strength, "$kind $field: no strength")
                }
                // Only a login's password has a start: the password its Generate press made, none before.
                for (input in b.rows().filterIsInstance<IphoneRow.Input>().filter { it.id.startsWith("$id.") }) {
                    if (input.id == "$id.password") assertNull(assertNotNull(input.start, "$kind: the password's start").start(), "$kind: nothing to start with") else assertNull(input.start, "$kind ${input.id}: no start")
                }
                val save = b.press("$id.save")
                assertEquals(listOf("$id.name"), save.sends, "$kind: the name sent")
                assertEquals(fields.map { "$id.$it" }, save.mayBeEmpty, "$kind: the fields and the notes, as typed or empty")
                b.actions.askLeaveAddingItem(n)
                b.actions.leaveAddingItem(n)
                assertNull(b.m.addingItem, "the bed: left")
            }
            b.crashes.none()
        }
    }

    // ---- 2. as typed ----

    /** Attack: a text trimmed, rewritten, dropped or put in another field, an item id handed, a favourite, the address list built otherwise. */
    @Test
    fun everyTypedTextReachesTheEngineAsTyped() {
        for (kind in KINDS) {
            val b = Bed()
            val n = b.add(kind)
            val texts = fieldsOf(kind).associateWith { TYPED.getValue(it) }
            val name = "Typed $kind"
            b.save(n, name, texts)
            assertNull(b.m.addingItem, "$kind: done")
            val asked = b.api.saves.single()
            assertEquals(kind, asked.kind, "$kind: its save, once")
            assertNull(asked.itemId, "$kind: a null item id")
            assertEquals(b.v, asked.vaultId, "$kind: the personal vault")
            assertFalse(favorite(asked), "$kind: not a favourite")
            assertEquals(texts - "address" + ("name" to name), handed(kind, asked), "$kind: every text exactly")
            if (kind == "login") assertEquals(listOf(TYPED.getValue("address")), assertNotNull(asked.login).uris, "the one address as the list")

            // The item reads back with them; the card's number without its spaces and a month of one digit with two, as the engine stores them.
            val item = b.itemNamed(name)
            val d = assertNotNull(b.fake().itemDetail(item))
            assertEquals(kind, d.type)
            assertEquals(texts.getValue("notes"), b.secret(item, SecretField.NOTES), "$kind: the notes")
            when (kind) {
                "login" -> {
                    assertEquals(texts.getValue("username"), d.username)
                    assertEquals(listOf(texts.getValue("address")), d.uris)
                    assertEquals(texts.getValue("password"), b.secret(item, SecretField.PASSWORD))
                    // The engine stores a bare key as a one-time address.
                    assertEquals("otpauth://totp/andvari?secret=" + texts.getValue("totp"), b.secret(item, SecretField.TOTP_SECRET))
                }
                "card" -> {
                    val c = assertNotNull(d.card)
                    assertEquals(texts.getValue("cardholder"), c.cardholder)
                    assertEquals("4111111111111111", b.secret(item, SecretField.CARD_NUMBER))
                    assertEquals("07", c.expMonth)
                    assertEquals(texts.getValue("expYear"), c.expYear)
                    assertEquals(texts.getValue("cardCode"), b.secret(item, SecretField.CARD_CODE))
                    assertEquals(texts.getValue("postalCode"), c.postalCode)
                }
            }

            // Held against the engine's own save of the same input.
            val e = Bed()
            val input = inputOf(kind, name, texts)
            e.crashes.scope.launch {
                val r = when (input) {
                    is LoginInput -> e.fake().saveLogin(null, input, e.v)
                    is CardInput -> e.fake().saveCard(null, input, e.v)
                    else -> e.fake().saveNote(null, input as NoteInput, e.v)
                }
                assertIs<ActionResult.Ok>(r)
            }
            val own = e.itemNamed(name)
            assertEquals(e.whole(own), b.whole(item), "$kind: as the engine's own save stores it")
            for (field in SecretField.entries) assertEquals(e.secret(own, field), b.secret(item, field), "$kind $field: as the engine's own save")
            b.crashes.none()
            e.crashes.none()
        }
    }

    // ---- 3. empty stays empty ----

    /** Attack: a field filled for an empty one, a typed text reaching another field, the name-only call changed. */
    @Test
    fun emptyStaysEmpty() {
        for (kind in KINDS) {
            // Only the name: the call as it was.
            val b = Bed()
            val n = b.add(kind)
            b.save(n, "Bare $kind")
            val asked = b.api.saves.single()
            assertNull(asked.itemId)
            assertEquals(b.v, asked.vaultId)
            assertFalse(favorite(asked))
            assertEquals(fieldsOf(kind).filter { it != "address" }.associateWith { "" } + ("name" to "Bare $kind"), handed(kind, asked), "$kind: every other text empty")
            if (kind == "login") assertEquals(listOf(""), assertNotNull(asked.login).uris, "the address as built from an empty field")
            b.crashes.none()

            // One field typed: that text and no other.
            for (field in fieldsOf(kind)) {
                val o = Bed()
                val on = o.add(kind)
                val text = TYPED.getValue(field)
                o.save(on, "One $field", mapOf(field to text))
                val one = o.api.saves.single()
                val want = fieldsOf(kind).filter { it != "address" }.associateWith { if (it == field) text else "" } + ("name" to "One $field")
                assertEquals(want, handed(kind, one), "$kind $field: that text alone")
                if (kind == "login") assertEquals(listOf(if (field == "address") text else ""), assertNotNull(one.login).uris, "$field: the addresses")
                o.crashes.none()
            }
        }
    }

    // ---- 4. earlier and later ----

    /** Attack: a kept press saving into a later editor, a second press handing the first press's texts. */
    @Test
    fun earlierPressesAndASecondSave() {
        val b = Bed()
        val n1 = b.add("login")
        val kept = b.press("$NEW$n1.save").tap
        val keptTexts = b.typed(n1, "Kept", fieldsOf("login").associateWith { TYPED.getValue(it) })
        b.actions.askLeaveAddingItem(n1)
        b.actions.leaveAddingItem(n1)
        val n2 = b.add("login")
        kept.press(keptTexts)
        kept.press(b.typed(n2, "Kept", fieldsOf("login").associateWith { TYPED.getValue(it) }))
        assertTrue(b.api.saves.isEmpty(), "a kept press saves nothing")
        assertEquals(n2, b.m.addingItem?.number, "the later editor stands")

        // After a failed save the editor stays, and the second press hands its own texts.
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val first = fieldsOf("login").associateWith { "k11-first-$it" } + ("totp" to "JBSWY3DPEHPK3PXP")
        b.save(n2, "First", first)
        assertNotNull(b.m.addingItem?.said, "the bed: refused")
        assertEquals(n2, b.m.addingItem?.number, "the editor stays")
        val second = fieldsOf("login").associateWith { "k11-second-$it" } + ("totp" to "GEZDGNBVGY3TQOJQ")
        b.save(n2, "Second", second)
        assertEquals(2, b.api.saves.size, "two saves")
        assertEquals(second - "address" + ("name" to "Second"), handed("login", b.api.saves[1]), "the second press's texts")
        assertEquals(listOf(second.getValue("address")), assertNotNull(b.api.saves[1].login).uris)
        assertNull(b.m.addingItem, "done")
        b.crashes.none()
    }

    // ---- 5. the existing item's editor ----

    /** Attack: the existing item's editor losing a start, a field, an id or a Save list to the new one's. */
    @Test
    fun theExistingEditorStaysAsItWas() {
        val b = Bed()
        val items = mapOf(
            "login" to b.fake().seedLogin(b.v, "Mail", "k11-user", "k11-pass", "https://k11.example"),
            "card" to b.fake().seedCard(b.v, "Visa", "4111111111111111", "07", "2031"),
            "note" to b.fake().seedNote(b.v, "Plans", "k11-note"),
        )
        b.seen()
        for ((kind, item) in items) {
            assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.single { it.id == item }.tap.press(emptyMap())
            b.tap("${IphoneItemEditRows.ROOT}.$item")
            val e = assertNotNull(b.m.itemOnShow.value?.editor, "$kind: the editor stands").number
            val id = "${IphoneItemEditRows.ROOT}.$e"
            val fields = fieldsOf(kind)
            val ids = b.ids().filter { it.startsWith("$id.") }
            // A kept secret has its Show press directly under it; a login's Generate press stands under its password's.
            val kept = KEPT.getValue(kind)
            val drawn = fields.flatMap {
                listOf("$id.$it") +
                    (if (it in kept) listOf("$id.$it.show") else emptyList()) +
                    (if (it == "password") listOf("$id.generate") else emptyList())
            }
            assertEquals(listOf("$id.back", "$id.title", "$id.name") + drawn + listOf("$id.save"), ids, "$kind: its rows")
            for (field in fields) {
                val input = assertIs<IphoneRow.Input>(b.row("$id.$field"))
                assertNotNull(input.start, "$kind $field: its start")
                assertEquals(field in kept, input.kept != null, "$kind $field: kept only where a secret is stored")
                assertEquals(LOOKS.getValue(field).second, input.kind)
                assertEquals(field in EYED, input.eye)
            }
            assertNotNull(assertIs<IphoneRow.Input>(b.row("$id.name")).start, "$kind: the name's start")
            val save = b.press("$id.save")
            assertEquals(listOf("$id.name"), save.sends)
            assertEquals(fields.map { "$id.$it" }, save.mayBeEmpty)
            b.actions.askLeaveItemEditor(item, e)
            b.actions.leaveItemEditor(item, e)
            b.actions.closeItem()
            assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        }
        b.crashes.none()
    }

    /**
     * Attack: a line saying a part is not drawn kept in either editor, which Android draws nothing in place of; the notes
     * no longer directly before the save.
     */
    @Test
    fun neitherEditorSaysAPartIsNotDrawn() {
        val b = Bed()
        val items = mapOf(
            "login" to b.fake().seedLogin(b.v, "Mail", "k11-user", "k11-pass", "https://k11.example"),
            "card" to b.fake().seedCard(b.v, "Visa", "4111111111111111", "07", "2031"),
            "note" to b.fake().seedNote(b.v, "Plans", "k11-note"),
        )
        b.seen()
        assertTrue(items.size < 10, "the bed: a bounded walk")
        for ((kind, item) in items) {
            assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.single { it.id == item }.tap.press(emptyMap())
            b.tap("${IphoneItemEditRows.ROOT}.$item")
            val e = assertNotNull(b.m.itemOnShow.value?.editor, "$kind: the editor stands").number
            val id = "${IphoneItemEditRows.ROOT}.$e"
            val ids = b.ids().filter { it.startsWith("$id.") }
            assertTrue(ids.none { it.endsWith(".notDrawn") }, "$kind edited: $ids")
            // Kept notes (the note's text) have their Show press between them and the save.
            val notes = ids.indexOf("$id.${IphoneItemEditRows.NOTES}")
            val step = if ("notes" in KEPT.getValue(kind)) {
                assertEquals("$id.${IphoneItemEditRows.NOTES}.show", ids.getOrNull(notes + 1), "$kind edited: the notes' Show press under them")
                2
            } else {
                1
            }
            assertEquals("$id.save", ids.getOrNull(notes + step), "$kind edited: the save after the notes")
            b.actions.askLeaveItemEditor(item, e)
            b.actions.leaveItemEditor(item, e)
            b.actions.closeItem()
            assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        }
        for (kind in KINDS) {
            val n = b.add(kind)
            val id = "$NEW$n"
            val ids = b.ids().filter { it.startsWith("$id.") }
            assertTrue("$id.save" in ids, "the bed: the new $kind's editor stands: $ids")
            assertTrue(ids.none { it.endsWith(".notDrawn") }, "new $kind: $ids")
            assertEquals("$id.save", ids.getOrNull(ids.indexOf("$id.${IphoneItemEditRows.NOTES}") + 1), "new $kind: the save after the notes")
            b.actions.askLeaveAddingItem(n)
            b.actions.leaveAddingItem(n)
        }
        b.crashes.none()
    }

    // ---- 6. ids, scenes, nothing held ----

    /** Attack: an id twice, a scene that no longer builds, a typed text held by the editor's hold or a flow. */
    @Test
    fun idsScenesAndNoTextHeld() {
        for (kind in KINDS) {
            val b = Bed()
            b.shared()
            val n = b.add(kind)
            assertEquals(b.ids().toSet().size, b.ids().size, "$kind: no id twice")
            val texts = fieldsOf(kind).associateWith { "k11-held-$it" }
            b.api.holding = true
            b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
            b.save(n, "k11-held-name", texts)
            val running = assertNotNull(b.m.addingItem)
            assertTrue(running.saving, "the bed: the save runs")
            assertFalse(running.toString().contains("k11-held"), "$kind: nothing typed held while it runs")
            assertTrue(watchedOf(b.m).none { shownText(it.second.value).contains("k11-held") }, "$kind: no flow holds it while it runs")
            b.api.release()
            val after = assertNotNull(b.m.addingItem)
            assertNotNull(after.said, "the bed: refused")
            assertFalse(after.toString().contains("k11-held"), "$kind: nothing typed held after it")
            assertTrue(watchedOf(b.m).none { shownText(it.second.value).contains("k11-held") }, "$kind: no flow holds it after it")
            assertIs<IphoneRow.Back>(b.row("$NEW$n.back")).tap.press(emptyMap())
            assertEquals(b.ids().toSet().size, b.ids().size, "$kind: with its message and its question, no id twice")
            b.crashes.none()
        }
        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            assertTrue(IphoneScreens(m, c.scope, {}).rows.rows.isNotEmpty(), "$scene builds")
            c.none()
        }
    }
}
