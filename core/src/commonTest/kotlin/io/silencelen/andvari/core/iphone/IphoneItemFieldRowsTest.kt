package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The field among the walked [rows] whose value carries [valueId]: exactly one. */
internal fun fieldOf(rows: List<IphoneRow>, valueId: String): IphoneRow.Field =
    rows.filterIsInstance<IphoneRow.Field>().single { it.valueId == valueId }

/** What the field among the walked [rows] whose value carries [valueId] shows as its value. */
internal fun fieldValue(rows: List<IphoneRow>, valueId: String): String = fieldOf(rows, valueId).value.shown()

/** Every text one row shows, a field's label and value included; the presses a row holds are rows of the walk. */
internal fun rowTexts(r: IphoneRow): List<String> = when (r) {
    is IphoneRow.Title -> listOf(r.text.shown())
    is IphoneRow.Line -> listOf(r.text.shown())
    is IphoneRow.Moment -> listOf(r.label.shown())
    is IphoneRow.Notice -> listOf(r.text.shown())
    is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
    is IphoneRow.Back -> listOf(r.label.shown())
    is IphoneRow.Input -> listOf(r.label.shown())
    is IphoneRow.Tick -> listOf(r.label.shown())
    is IphoneRow.Pick -> listOfNotNull(r.label.shown(), r.detail?.shown())
    is IphoneRow.Waiting -> listOf(r.text.shown())
    is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
    is IphoneRow.Field -> listOf(r.label.shown(), r.value.shown())
    is IphoneRow.Scan -> listOf(r.label.shown())
    is IphoneRow.Picture -> listOfNotNull(r.label?.shown())
    is IphoneRow.Ask -> listOf(r.question.shown())
    is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title.shown(), it.detail?.shown(), it.mark?.shown()) }
    is IphoneRow.Header -> listOf(r.line.shown())
    else -> emptyList()
}

/** An item's page on the iPhone draws each of its fields as one field row, its presses held by that row. */
class IphoneItemFieldRowsTest {
    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val v = FakeVaultContent.PERSONAL_VAULT_ID

        init {
            // These cases are of what the rows show, not of the ask (IphoneOneRoadTest has those): it is off.
            api.askOff()
            m.onSnapshot(api.snapshot)
        }

        fun content(): FakeVaultContent = assertNotNull(api.fakeContent, "the bed: the vault is open")
        fun seed(doc: ItemDoc): String = content().seed(v, doc).also { m.onSnapshot(api.snapshot) }
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun fields(): List<IphoneRow.Field> = rows().filterIsInstance<IphoneRow.Field>()
        fun field(id: String): IphoneRow.Field = assertIs(rows().single { it.id == id }, id)
        fun texts(): List<String> = rows().flatMap { rowTexts(it) }

        fun open(item: String) {
            screens.actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        fun move(ms: Long) {
            api.fakeContent?.let { it.nowMs += ms }
            clock.now += ms
        }
    }

    private fun ph(t: IphoneText): IphonePlaceholder = assertIs<IphoneText.Ph>(t).placeholder

    private companion object {
        const val PW = "vault.item.password"
        const val COPIED_MS = 3_500L
        const val HELD = "f4-held-word"
        const val NUM = "4111111111114242"
        const val CVC = "f4-cvc-text"
        const val BODY = "f4-card-body"

        fun record() = PasskeyRecord(
            credentialId = "Y3JlZC1mNA", rpId = "sign.f4.example", rpName = "F4", userHandle = "dXNlci1mNA",
            userName = "f4@f4.example", userDisplayName = "F4", alg = -7, privateKey = "S0VZLUY0",
            createdAt = 1_000L,
        )

        fun login() = ItemDoc(
            type = "login", name = "Bank",
            login = LoginData("f4-user", HELD, listOf("https://a.f4.example", "https://b.f4.example"), passkey = record()),
        )

        fun card() = ItemDoc(type = "card", name = "Cd", notes = BODY, card = CardData("R K", NUM, "07", "2031", CVC, null, "K9"))
    }

    /** Attack: a hidden password's text stands in any row, a field's member or a press it holds. */
    @Test
    fun aHiddenPasswordStandsNowhereOnThePage() {
        val b = Bed()
        val item = b.seed(login())
        b.open(item)
        assertTrue(b.texts().none { it.contains(HELD) }, "no text of the password")
        assertTrue(b.ids().none { it.contains(HELD) } && !b.screens.rows.screenKey.contains(HELD), "in no id and not in the key")
        val f = b.field(PW)
        assertTrue(f.masked, "masked")
        assertEquals(IphoneItemRows.MASK, f.value.shown())
        assertEquals("$PW.value", f.valueId)
        assertEquals(IphonePlaceholder.ITEM_PASSWORD, ph(f.label))
        b.crashes.none()
    }

    /** Attack: the eye press shows nothing, keeps its show id once shown, or a hide leaves the text. */
    @Test
    fun theEyePressShowsAndHidesTheValue() {
        val b = Bed()
        val item = b.seed(login())
        b.open(item)
        val eye = assertNotNull(b.field(PW).eyePress, "an eye press")
        assertEquals("$PW.show.$item", eye.id)
        assertEquals(IphonePlaceholder.ITEM_REVEAL, ph(eye.label))
        eye.tap.press(emptyMap())
        val shown = b.field(PW)
        assertEquals(HELD, shown.value.shown())
        assertFalse(shown.masked, "not masked")
        val hide = assertNotNull(shown.eyePress, "an eye press")
        assertEquals("$PW.hide.$item", hide.id)
        assertEquals(IphonePlaceholder.ITEM_HIDE, ph(hide.label))
        hide.tap.press(emptyMap())
        val hidden = b.field(PW)
        assertTrue(hidden.masked, "masked again")
        assertEquals(IphoneItemRows.MASK, hidden.value.shown())
        assertEquals("$PW.show.$item", hidden.eyePress?.id)
        assertTrue(b.texts().none { it.contains(HELD) }, "no text after the hide")
        b.crashes.none()
    }

    /** Attack: a copy of a hidden field unmasks it, marks another field, or its mark outlives the copied time. */
    @Test
    fun aCopyOfAHiddenPasswordMarksOnlyItsField() {
        val b = Bed()
        val item = b.seed(login())
        b.open(item)
        val press = assertNotNull(b.field(PW).clipPress, "a clip press")
        assertEquals("$PW.copy.$item", press.id)
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(press.label))
        assertFalse(b.field(PW).clipDone)
        val clip = assertNotNull(b.screens.copyStored(press.tap), "a clip")
        assertEquals(HELD, clip.text)
        assertTrue(b.texts().none { it.contains(HELD) }, "the page holds only the mask")
        val f = b.field(PW)
        assertTrue(f.masked && f.value.shown() == IphoneItemRows.MASK, "still masked")
        assertTrue(f.clipDone, "done on the copied field")
        assertEquals(listOf(PW), b.fields().filter { it.clipDone }.map { it.id }, "done on no other field")
        assertEquals(IphonePlaceholder.ITEM_COPIED, ph(assertNotNull(f.clipPress).label))
        val ids = b.ids()
        val at = ids.indexOf(PW)
        assertEquals(listOf(PW, "$PW.show.$item", "$PW.copy.$item", "$PW.copy.said"), ids.subList(at, at + 4), "the line follows the field")
        b.move(COPIED_MS)
        b.m.tick()
        assertTrue(b.fields().none { it.clipDone }, "no field done after the time")
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(assertNotNull(b.field(PW).clipPress).label))
        assertFalse(b.ids().contains("$PW.copy.said"), "the line gone")
        b.crashes.none()
    }

    /** Attack: an id of a field's label, value, eye or copy is lost or stands twice in the field rows. */
    @Test
    fun noIdOfAFieldIsLost() {
        val b = Bed()
        val l = b.seed(login())
        val c = b.seed(card())
        fun found(want: List<String>, what: String) {
            val all = b.rows().map { it.id } + b.fields().map { it.valueId }
            for (id in want) assertEquals(1, all.count { it == id }, "$what: $id once")
            println("$what:")
            for (r in b.rows()) {
                if (r is IphoneRow.Field) println("  ${r.id} Field value=${r.valueId} mono=${r.mono} masked=${r.masked} eye=${r.eyePress?.id} clip=${r.clipPress?.id}")
                else println("  ${r.id} ${r::class.simpleName}")
            }
        }
        b.open(l)
        val loginIds = listOf(
            "vault.item.username", "vault.item.username.value", "vault.item.username.copy.$l",
            "vault.item.password", "vault.item.password.value", "vault.item.password.show.$l", "vault.item.password.copy.$l",
            "vault.item.address.0", "vault.item.address.0.value", "vault.item.address.0.open.$l", "vault.item.address.0.copy.$l",
            "vault.item.address.1", "vault.item.address.1.value", "vault.item.address.1.open.$l", "vault.item.address.1.copy.$l",
            "vault.item.passkey", "vault.item.passkey.value",
        )
        found(loginIds, "login")
        assertEquals(
            mapOf("vault.item.username" to true, "vault.item.password" to true, "vault.item.address.0" to true, "vault.item.address.1" to true, "vault.item.passkey" to true),
            b.fields().associate { it.id to it.mono },
        )
        assertEquals(
            listOf("vault.item.address.0.copy.$l", "vault.item.address.1.copy.$l", null),
            listOf("vault.item.address.0", "vault.item.address.1", "vault.item.passkey").map { b.field(it).clipPress?.id },
            "a website's copy; no press on the passkey's site",
        )
        assertEquals(
            listOf("vault.item.address.0.open.$l", "vault.item.address.1.open.$l", null),
            listOf("vault.item.address.0", "vault.item.address.1", "vault.item.passkey").map { b.field(it).openPress?.id },
            "a website's open press; none on the passkey's site",
        )
        b.field("vault.item.password").eyePress?.tap?.press(emptyMap())
        found(listOf("vault.item.password.hide.$l"), "login shown")
        b.screens.actions.closeItem()
        b.open(c)
        val cardIds = listOf(
            "vault.item.cardholder", "vault.item.cardholder.value", "vault.item.cardholder.copy.$c",
            "vault.item.cardNumber", "vault.item.cardNumber.value", "vault.item.cardNumber.show.$c", "vault.item.cardNumber.copy.$c",
            "vault.item.expiry", "vault.item.expiry.value", "vault.item.expiry.copy.$c",
            "vault.item.cardCode", "vault.item.cardCode.value", "vault.item.cardCode.show.$c", "vault.item.cardCode.copy.$c",
            "vault.item.postal", "vault.item.postal.value", "vault.item.postal.copy.$c",
            "vault.item.notes", "vault.item.notes.value", "vault.item.notes.show.$c", "vault.item.notes.copy.$c",
        )
        found(cardIds, "card")
        assertEquals(
            mapOf(
                "vault.item.cardholder" to false, "vault.item.cardNumber" to true, "vault.item.expiry" to true,
                "vault.item.cardCode" to true, "vault.item.postal" to true, "vault.item.notes" to false,
            ),
            b.fields().associate { it.id to it.mono },
        )
        for (f in listOf("vault.item.cardNumber", "vault.item.cardCode", "vault.item.notes")) b.field(f).eyePress?.tap?.press(emptyMap())
        found(listOf("vault.item.cardNumber.hide.$c", "vault.item.cardCode.hide.$c", "vault.item.notes.hide.$c"), "card shown")
        b.crashes.none()
    }

    /** Attack: showing the card's number shows its code, or one mask stands for both. */
    @Test
    fun theCardsNumberAndCodeAreMaskedEachOnItsOwn() {
        val b = Bed()
        val c = b.seed(card())
        b.open(c)
        val number = "vault.item.cardNumber"
        val code = "vault.item.cardCode"
        assertTrue(b.field(number).masked && b.field(code).masked, "both masked")
        b.field(number).eyePress?.tap?.press(emptyMap())
        assertEquals(NUM, fieldValue(b.rows(), "$number.value"))
        assertFalse(b.field(number).masked)
        assertTrue(b.field(code).masked, "the code stays masked")
        assertEquals(IphoneItemRows.MASK, fieldValue(b.rows(), "$code.value"))
        assertTrue(b.texts().none { it.contains(CVC) }, "no text of the code")
        b.field(code).eyePress?.tap?.press(emptyMap())
        b.field(number).eyePress?.tap?.press(emptyMap())
        assertEquals(CVC, fieldValue(b.rows(), "$code.value"))
        assertTrue(b.field(number).masked, "the number masked again")
        assertTrue(b.texts().none { it.contains(NUM) }, "no text of the number")
        b.crashes.none()
    }

    /** Attack: a login with no username and no website draws a row for either. */
    @Test
    fun aMissingFieldDrawsNoRow() {
        val b = Bed()
        val item = b.seed(ItemDoc(type = "login", name = "Bare", login = LoginData(null, HELD, emptyList())))
        b.open(item)
        val ids = b.ids()
        assertTrue(ids.none { it == "vault.item.username" || it.startsWith("vault.item.username.") }, "no username")
        assertTrue(ids.none { it.startsWith("vault.item.address") }, "no website")
        assertEquals(listOf(PW), b.fields().map { it.id }, "the password alone")
        b.crashes.none()
    }

    /** The fake, its content holding a history with one version whose password is answered at a read. */
    private class Versions(val fake: FakeAppApi) : AppApi by fake, io.silencelen.andvari.core.app.AskAgainApi by fake {
        var history: ItemHistoryView? = null
        var onOpen: List<ItemVersionView>? = null
        private var handed: Content? = null

        /** The ask inside its grace: it answers at once with what the content gives. */
        override fun requestHistoryPassword(itemId: String, rev: Long, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) =
            onResult(content?.historyPassword(itemId, rev))

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued,
                        serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                history = onOpen?.let { ItemHistoryView(itemId, it, true) }
                return ActionResult.Ok
            }

            override fun closeItemHistory() {
                history = null
            }

            override fun historyPassword(itemId: String, rev: Long): String? = "f4-held-$rev"
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** Attack: an earlier version's password draws as loose rows, unmasked, or under another version's ids. */
    @Test
    fun anEarlierVersionsPasswordIsOneFieldRow() {
        val crashes = Crashes()
        val api = Versions(fake(FakeScene.VAULTS))
        val m = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        val item = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "f4-user", HELD, "https://f4.example")
        m.onSnapshot(api.snapshot)
        screens.actions.openItem(item)
        api.onOpen = listOf(ItemVersionView(rev = 7, archivedAtMs = 1_700_000_000_000L, name = "Bank v7", detail = null, hasPassword = true))
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        assertIs<IphoneRow.Press>(rows().single { it.id == "vault.item.history.open.$item" }).tap.press(emptyMap())
        val root = "vault.item.history.7.password"
        val fields = rows().filterIsInstance<IphoneRow.Field>().filter { it.id.startsWith("vault.item.history.") }
        assertEquals(listOf(root), fields.map { it.id }, "one field row")
        val hidden = fieldOf(rows(), "$root.value")
        assertTrue(hidden.masked && hidden.value.shown() == IphoneItemRows.MASK, "hidden first")
        assertTrue(hidden.mono)
        assertEquals("$root.copy.$item", hidden.clipPress?.id)
        val eye = assertNotNull(hidden.eyePress, "an eye press")
        assertEquals("$root.show.$item", eye.id)
        assertTrue(rows().flatMap { rowTexts(it) }.none { it.contains("f4-held-7") }, "no text while hidden")
        eye.tap.press(emptyMap())
        val shown = fieldOf(rows(), "$root.value")
        assertEquals("f4-held-7", shown.value.shown())
        assertFalse(shown.masked)
        assertEquals("$root.hide.$item", shown.eyePress?.id)
        crashes.none()
    }

    /** The fake, its content's list giving every card [lastFour] in place of the last four worked out from its number. */
    private class LastFour(val fake: FakeAppApi, val lastFour: String?) : AppApi by fake {
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items.map { if (it.type == "card") it.copy(cardLastFour = lastFour) else it },
                        query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync, queued = s.queued,
                        serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** Attack: a card whose list gives no last four shows a part of its number in their place, or is spoken as dots. */
    @Test
    fun aCardWhoseSummaryGivesNoLastFourIsHiddenAsEveryOtherSecret() {
        for (given in listOf<String?>(null, "")) {
            val crashes = Crashes()
            val api = LastFour(fake(FakeScene.VAULTS), given)
            val m = model(api, crashes, HandClock(1_000L).read)
            val screens = IphoneScreens(m, crashes.scope, {})
            m.onSnapshot(api.snapshot)
            val item = assertNotNull(api.fake.fakeContent, "the bed: the vault is open").seed(FakeVaultContent.PERSONAL_VAULT_ID, card())
            m.onSnapshot(api.snapshot)
            screens.actions.openItem(item)
            val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            val n = fieldOf(rows, "vault.item.cardNumber.value")
            assertEquals(IphoneItemRows.MASK, n.value.shown(), "given ${given?.let { "'$it'" }}")
            assertTrue(n.masked, "masked")
            assertEquals(IphonePlaceholder.ITEM_HIDDEN_VALUE_SPOKEN, ph(assertNotNull(n.spoken, "spoken")))
            assertEquals("Hidden", n.spoken?.shown())
            crashes.none()
        }
    }

    /**
     * Attack: a hidden field other than the password and the card's number (a field of a page's own, the card's code, the
     * notes, an earlier version's password) is spoken as dots or shows another mask, or a field never hidden is given a
     * spoken value.
     */
    @Test
    fun everyOtherHiddenFieldShowsTheMaskAndIsSpokenAsHiddenAndAPlainFieldHasNoSpokenValue() {
        fun hiddenAsEveryOther(f: IphoneRow.Field, what: String) {
            assertEquals(IphoneItemRows.MASK, f.value.shown(), what)
            assertTrue(f.masked, "$what: masked")
            assertEquals(IphonePlaceholder.ITEM_HIDDEN_VALUE_SPOKEN, ph(assertNotNull(f.spoken, "$what: spoken")))
            assertEquals("Hidden", f.spoken?.shown(), what)
        }
        // A hidden field of a page's own, made by the form with a label of its own.
        val r = RowsBed()
        val eye = r.form.press("own.eye", IphoneText.Plain("eye"), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run -> run.done() }
        hiddenAsEveryOther(r.form.secretField("own", IphoneText.Plain("PIN"), null, false, eye), "a field of its own")
        // The card's code and its notes, on the card's page; a field never hidden has no spoken value.
        val b = Bed()
        b.open(b.seed(card()))
        hiddenAsEveryOther(b.field("vault.item.cardCode"), "the code")
        hiddenAsEveryOther(b.field("vault.item.notes"), "the notes")
        for (plain in listOf("vault.item.cardholder", "vault.item.expiry")) {
            assertNull(b.field(plain).spoken, plain)
            assertFalse(b.field(plain).masked, plain)
        }
        // An earlier version's password, while hidden.
        val crashes = Crashes()
        val api = Versions(fake(FakeScene.VAULTS))
        val m = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val item = assertNotNull(api.fake.fakeContent, "the bed: the vault is open").seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "f4-user", HELD, "https://f4.example")
        m.onSnapshot(api.snapshot)
        screens.actions.openItem(item)
        api.onOpen = listOf(ItemVersionView(rev = 7, archivedAtMs = 1_700_000_000_000L, name = "Bank v7", detail = null, hasPassword = true))
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        assertIs<IphoneRow.Press>(rows().single { it.id == "vault.item.history.open.$item" }).tap.press(emptyMap())
        hiddenAsEveryOther(fieldOf(rows(), "vault.item.history.7.password.value"), "an earlier version's password")
        r.crashes.none()
        b.crashes.none()
        crashes.none()
    }
}
