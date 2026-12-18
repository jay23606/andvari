package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An item's own page in the open vault on the iPhone, over the engine's fake as the iPhone runs it. */
class IphoneItemRowsTest {
    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val k = KitBed(scene)
        val parts = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(k.m, k.crashes.scope, { parts += it })
        val m: IphoneTrustModel get() = k.m

        fun fake(): FakeVaultContent = assertNotNull(k.fake.fakeContent, "the bed: the vault is open")
        fun state(): ContentState = assertNotNull(m.contentState.value, "the bed: a state is followed")
        fun seen() = k.seen()
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

        /** The ids of [list], each field's id followed by its value's id, then by the presses it holds. */
        fun fieldIds(list: IphoneRowList): List<String> =
            all(list).flatMap { r -> if (r is IphoneRow.Field) listOf(r.id, r.valueId) else listOf(r.id) }.filter { !it.startsWith("frame.") }
        fun field(id: String, list: IphoneRowList): IphoneRow.Field = assertIs(all(list).single { it.id == id }, id)
        inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList): T = assertIs<T>(all(list).single { it.id == id }, id)

        var login = ""
        var card = ""
        var note = ""

        /** Three items: a login, a card, a note. */
        fun seedThree() {
            val f = fake()
            login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
            card = f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
            note = f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, k.api.snapshot.phase, "the bed: opened again")
        }

        fun entry(id: String, list: IphoneRowList = screens.rows): IphoneEntry =
            row<IphoneRow.Many>(IphoneVaultRows.ITEMS, list).entries.single { it.id == id }

        /** A tap on the entry of [id] in the list on show; the page it opened. */
        fun open(id: String): IphoneRowList {
            entry(id).tap.press(emptyMap())
            return screens.rows
        }

        fun back(list: IphoneRowList = screens.rows) = row<IphoneRow.Back>(IphoneItemRows.BACK, list).tap.press(emptyMap())
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    /** Every text a list shows, as shown. */
    private fun texts(rows: List<IphoneRow>): List<String> = rows.flatMap { r ->
        when (r) {
            is IphoneRow.Title -> listOf(r.text.shown())
            is IphoneRow.Line -> listOf(r.text.shown())
            is IphoneRow.Notice -> listOf(r.text.shown())
            is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
            is IphoneRow.Back -> listOf(r.label.shown())
            is IphoneRow.Input -> listOf(r.label.shown())
            is IphoneRow.Waiting -> listOf(r.text.shown())
            is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title.shown(), it.detail?.shown(), it.mark?.shown()) }
            is IphoneRow.Header -> listOf(r.line.shown())
            is IphoneRow.Field -> listOf(r.label.shown(), r.value.shown())
            else -> emptyList()
        }
    }

    /** The kind line as the Android page composes it, from what the content says of [id]. */
    private fun kindLine(b: Bed, id: String): String {
        val c = assertNotNull(b.m.content.value)
        val d = assertNotNull(c.itemDetail(id), "the bed: the item stands")
        val kind = words(
            when (d.type) {
                "login" -> IphonePlaceholder.KIND_LOGIN
                "card" -> IphonePlaceholder.KIND_CARD
                "note" -> IphonePlaceholder.KIND_NOTE
                else -> IphonePlaceholder.KIND_OTHER
            },
        )
        return (listOfNotNull(kind, d.card?.summary, c.vaultName(d.vaultId)) + listOfNotNull(words(IphonePlaceholder.ITEM_VIEW_ONLY).takeIf { !d.editable }))
            .joinToString(" · ")
    }

    /** The first part of each id of a secret's rows. */
    private val secretRows = listOf(IphoneItemRows.PASSWORD_ROW, IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)

    private fun ofASecret(id: String): Boolean = secretRows.any { id == it || id.startsWith("$it.") }

    /** The page's ids but the secrets' rows, which [IphoneItemHiddenFieldsTest] pins. */
    private fun pageIds(b: Bed, l: IphoneRowList): List<String> = b.fieldIds(l).filter { it.startsWith("vault.") && !ofASecret(it) }

    private fun personal(b: Bed): String = assertNotNull(b.m.content.value?.vaultName(FakeVaultContent.PERSONAL_VAULT_ID), "the bed: the vault has a name")

    /** Attack: the page misses a row Android draws, draws one it does not, composes the kind line otherwise, or keeps the search or the list. */
    @Test
    fun aTapOnAnEntryOpensThatItemsPage() {
        val b = Bed()
        b.seedThree()
        val vault = personal(b)

        val l = b.open(b.login)
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the model holds the item")
        assertEquals(
            listOf(
                IphoneItemRows.BACK, IphoneItemRows.NAME, IphoneItemRows.KIND,
                IphoneItemRows.USERNAME, IphoneItemRows.USERNAME + ".value", IphoneItemRows.USERNAME + ".copy." + b.login, IphoneItemRows.ADDRESS + ".0", IphoneItemRows.ADDRESS + ".0.value",
                IphoneItemRows.ADDRESS + ".0.open." + b.login, IphoneItemRows.ADDRESS + ".0.copy." + b.login,
                IphoneItemRows.STATUS_GAP, IphoneItemRows.HEALTH_STRENGTH, IphoneItemRows.HEALTH_USED, IphoneItemRows.STATUS_END, IphoneItemRows.HISTORY_OPEN + "." + b.login,
                IphoneItemEditRows.ROOT + "." + b.login, IphoneItemRows.DELETE + "." + b.login, IphoneItemRows.MOVE + "." + b.login, IphoneVaultRows.LOCK,
            ),
            pageIds(b, l),
        )
        assertEquals(b.ids(l).toSet().size, b.ids(l).size, "no id twice")
        val back = b.row<IphoneRow.Back>(IphoneItemRows.BACK, l)
        assertEquals(words(IphonePlaceholder.ITEM_BACK), back.label.shown())
        assertTrue(back.enabled)
        assertEquals("Bank", b.row<IphoneRow.Title>(IphoneItemRows.NAME, l).text.shown())
        assertEquals(kindLine(b, b.login), b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).line.shown())
        assertEquals(words(IphonePlaceholder.KIND_LOGIN) + " \u00B7 " + vault, b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).line.shown())
        assertEquals(IphoneEntryKind.LOGIN, b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).kind)
        assertEquals("B", b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).initial)
        assertEquals(words(IphonePlaceholder.ITEM_USERNAME), b.field(IphoneItemRows.USERNAME, l).label.shown())
        assertEquals("rowan-k", fieldValue(b.all(l), IphoneItemRows.USERNAME + ".value"))
        assertEquals(words(IphonePlaceholder.ITEM_ADDRESS), b.field(IphoneItemRows.ADDRESS + ".0", l).label.shown())
        assertEquals("https://bank.example", fieldValue(b.all(l), IphoneItemRows.ADDRESS + ".0.value"))
        val history = b.row<IphoneRow.Press>(IphoneItemRows.HISTORY_OPEN + "." + b.login, l)
        assertEquals(IphonePlaceholder.HISTORY, (history.label as IphoneText.Ph).placeholder)
        assertEquals(IphonePressStyle.QUIET, history.style)
        assertEquals(words(IphonePlaceholder.LOCK), b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, l).label.shown())
        b.back(l)

        val c = b.open(b.card)
        assertEquals(
            listOf(
                IphoneItemRows.BACK, IphoneItemRows.NAME, IphoneItemRows.KIND, IphoneItemRows.EXPIRY, IphoneItemRows.EXPIRY + ".value",
                IphoneItemRows.EXPIRY + ".copy." + b.card, IphoneItemRows.HISTORY_OPEN + "." + b.card,IphoneItemEditRows.ROOT + "." + b.card, IphoneItemRows.DELETE + "." + b.card, IphoneItemRows.MOVE + "." + b.card, IphoneVaultRows.LOCK,
            ),
            pageIds(b, c),
        )
        val kind = b.row<IphoneRow.Header>(IphoneItemRows.KIND, c).line.shown()
        assertEquals(kindLine(b, b.card), kind)
        assertEquals(IphoneEntryKind.CARD, b.row<IphoneRow.Header>(IphoneItemRows.KIND, c).kind)
        assertEquals("T", b.row<IphoneRow.Header>(IphoneItemRows.KIND, c).initial)
        assertTrue(kind.contains("4242") && kind.startsWith(words(IphonePlaceholder.KIND_CARD) + " · ") && kind.endsWith(" · $vault"), kind)
        val expiry = assertNotNull(b.m.content.value?.cardExpiry(b.card))
        assertFalse(expiry.expired, "the bed: not expired")
        assertEquals(words(IphonePlaceholder.ITEM_EXPIRY), b.field(IphoneItemRows.EXPIRY, c).label.shown())
        assertEquals(expiry.label, fieldValue(b.all(c), IphoneItemRows.EXPIRY + ".value"))
        assertTrue(expiry.label.contains("2031"), expiry.label)
        b.back(c)

        val n = b.open(b.note)
        assertEquals(listOf(IphoneItemRows.BACK, IphoneItemRows.NAME, IphoneItemRows.KIND, IphoneItemRows.HISTORY_OPEN + "." + b.note, IphoneItemEditRows.ROOT + "." + b.note, IphoneItemRows.DELETE + "." + b.note, IphoneItemRows.MOVE + "." + b.note, IphoneVaultRows.LOCK), pageIds(b, n))
        assertEquals("Plans", b.row<IphoneRow.Title>(IphoneItemRows.NAME, n).text.shown())
        assertEquals(words(IphonePlaceholder.KIND_NOTE) + " \u00B7 " + vault, b.row<IphoneRow.Header>(IphoneItemRows.KIND, n).line.shown())
        assertEquals(IphoneEntryKind.NOTE, b.row<IphoneRow.Header>(IphoneItemRows.KIND, n).kind)
        assertEquals("P", b.row<IphoneRow.Header>(IphoneItemRows.KIND, n).initial)
        b.k.crashes.none()
    }

    /** Attack: a page, an id or a flow of the model holds a secret, or opening a page reveals one at the engine. */
    @Test
    fun noPageHoldsASecret() {
        val b = Bed()
        b.seedThree()
        val hidden = listOf("k9-unseen-word", "4111111111114242", "k9-note-body")
        for (id in listOf(b.login, b.card, b.note)) {
            val l = b.open(id)
            assertTrue(IphoneItemRows.NAME in b.ids(l), "the bed: the page")
            val shown = texts(b.all(l)) + b.ids(l) + watchedTexts(b.m)
            for (h in hidden) assertTrue(shown.none { it.contains(h) }, "nothing hidden stands: $h")
            b.back(l)
        }
        assertEquals(emptyList(), b.fake().recordedUses, "nothing was revealed")
        b.k.crashes.none()
    }

    /** Attack: before a press a row, an id or a flow shows any kind of secret, or a rich page differs from its bare twin's otherwise. */
    @Test
    fun beforeAPressEveryKindOfSecretStaysOffThePageAndOnlyItsRowsTellTheTwinsApart() {
        val b = Bed()
        val f = b.fake()
        val vault = FakeVaultContent.PERSONAL_VAULT_ID
        val full = f.seed(
            vault,
            ItemDoc(
                type = "login", name = "Full", notes = "m4-note-body",
                login = LoginData(
                    "m4-user", "m4-current-word", listOf("https://m4.example"), "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP",
                    listOf(PasswordHistoryEntry("m4-earlier-word", 1L)),
                ),
            ),
        )
        val bare = f.seed(vault, ItemDoc(type = "login", name = "Bare", login = LoginData("m4-user", null, listOf("https://m4.example"))))
        val fullCard = f.seed(
            vault,
            ItemDoc(type = "card", name = "Cd", notes = "m4-card-note", card = CardData("R K", "4111111111111111", "07", "2031", "m4-code-text", null, "K9")),
        )
        val bareCard = f.seed(vault, ItemDoc(type = "card", name = "Cd2", card = CardData("R K", null, "07", "2031", null, null, "K9")))
        val liveCode = assertNotNull(f.oneTimeCode(full), "the bed: the login has a one-time code").code
        assertTrue(f.passwordHistory(full).isNotEmpty(), "the bed: the login has an earlier password")
        val hidden = listOf(
            "m4-note-body", "m4-current-word", "JBSWY3DPEHPK3PXP", "m4-earlier-word", liveCode,
            "4111111111111111", "m4-code-text", "m4-card-note",
        )
        val ids = HashMap<String, List<String>>()
        for (id in listOf(full, bare, fullCard, bareCard)) {
            val l = b.open(id)
            assertTrue(IphoneItemRows.NAME in b.ids(l), "the bed: the page")
            val shown = texts(b.all(l)) + b.ids(l) + watchedTexts(b.m)
            for (h in hidden) assertTrue(shown.none { it.contains(h) }, "nothing hidden stands: $h")
            ids[id] = b.fieldIds(l)
            b.back(l)
        }
        fun secrets(item: String, vararg fields: String) = fields.flatMap { listOf(it, "$it.value", "$it.show.$item", "$it.copy.$item") }
        val fullIds = assertNotNull(ids[full])
        val fullCardIds = assertNotNull(ids[fullCard])
        /**
         * The ids of [item]'s page but its secrets' and its one-time code's rows and its password's strength, with the
         * item's id taken off the copy and open presses of its plain fields and off its Edit, Delete, move or copy and earlier
         * versions' presses.
         */
        fun plain(item: String, of: List<String>) = of.filter { !ofASecret(it) && !it.startsWith(IphoneItemRows.CODE) && it != IphoneItemRows.HEALTH_STRENGTH }
            .map { if (it == "${IphoneItemRows.DELETE}.$item") IphoneItemRows.DELETE else it }
            .map { if (it == "${IphoneItemRows.MOVE}.$item") IphoneItemRows.MOVE else it }
            .map { if (it == "${IphoneItemEditRows.ROOT}.$item") IphoneItemEditRows.ROOT else it }
            .map { if (it == "${IphoneItemRows.HISTORY_OPEN}.$item") IphoneItemRows.HISTORY_OPEN else it }
            .map { it.removeSuffix(".copy.$item") + if (it.endsWith(".copy.$item")) ".copy" else "" }
            .map { it.removeSuffix(".open.$item") + if (it.endsWith(".open.$item")) ".open" else "" }
        assertEquals(plain(bare, assertNotNull(ids[bare])), plain(full, fullIds), "a login with every secret draws the other rows of a bare login")
        assertEquals(secrets(full, IphoneItemRows.PASSWORD_ROW, IphoneItemRows.NOTES), fullIds.filter { ofASecret(it) }, "and its secrets' rows")
        assertTrue(assertNotNull(ids[bare]).none { ofASecret(it) }, "a bare login has no secret's row")
        assertEquals(plain(bareCard, assertNotNull(ids[bareCard])), plain(fullCard, fullCardIds), "a card with its number and code draws the other rows of a bare card")
        assertEquals(secrets(fullCard, IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES), fullCardIds.filter { ofASecret(it) }, "and its secrets' rows")
        assertTrue(assertNotNull(ids[bareCard]).none { ofASecret(it) }, "a bare card has no secret's row")
        assertEquals(emptyList(), b.fake().recordedUses, "nothing was revealed")
        b.k.crashes.none()
    }

    /** The content, counting the calls that would read a secret, and handing everything else on. */
    private class CountsReads(val inner: io.silencelen.andvari.core.app.content.VaultContent) :
        io.silencelen.andvari.core.app.content.VaultContent by inner {
        var reveals = 0
        var codes = 0
        var histories = 0
        var previous = 0

        override fun revealSecret(itemId: String, field: io.silencelen.andvari.core.app.SecretField): String? {
            reveals++
            return inner.revealSecret(itemId, field)
        }

        override fun oneTimeCode(itemId: String): io.silencelen.andvari.core.app.OneTimeCode? {
            codes++
            return inner.oneTimeCode(itemId)
        }

        override fun passwordHistory(itemId: String): List<Long> {
            histories++
            return inner.passwordHistory(itemId)
        }

        override fun previousPassword(itemId: String, index: Int): String? {
            previous++
            return inner.previousPassword(itemId, index)
        }
    }

    private class HandsCounting(val fake: io.silencelen.andvari.core.app.fake.FakeAppApi) : io.silencelen.andvari.core.app.AppApi by fake {
        private var handed: CountsReads? = null

        override val content: io.silencelen.andvari.core.app.content.VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else CountsReads(c).also { handed = it }
            }

        val counts: CountsReads get() = assertNotNull(handed, "the bed: the content was handed")
    }

    /** Attack: opening a page with its secrets' presses, going back or opening again asks the engine for a secret, a code, or the earlier passwords. */
    @Test
    fun openingPagesNeverAsksTheEngineForASecretBeforeAPress() {
        val crashes = Crashes()
        val api = HandsCounting(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        val vault = FakeVaultContent.PERSONAL_VAULT_ID
        val ids = listOf(
            f.seed(
                vault,
                ItemDoc(
                    type = "login", name = "Full", notes = "m4-note-body",
                    login = LoginData("m4-user", "m4-current-word", listOf("https://m4.example"), "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP", listOf(PasswordHistoryEntry("m4-earlier-word", 1L))),
                ),
            ),
            f.seed(vault, ItemDoc(type = "login", name = "Bare", login = LoginData("m4-user", null, listOf("https://m4.example")))),
            f.seed(vault, ItemDoc(type = "card", name = "Cd", card = CardData("R K", "4111111111111111", "07", "2031", "m4-code-text", null, "K9"))),
            f.seedNote(vault, "Plans", "m4-note-body"),
        )
        fun rowsOf(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        for (round in 1..2) {
            for (id in ids) {
                val many = rowsOf().single { it.id == IphoneVaultRows.ITEMS } as IphoneRow.Many
                many.entries.single { it.id == id }.tap.press(emptyMap())
                val page = rowsOf()
                assertTrue(page.any { it.id == IphoneItemRows.NAME }, "the bed: the page of $id, round $round")
                val shown = texts(page) + page.map { it.id } + watchedTexts(m)
                for (h in listOf("m4-current-word", "m4-note-body", "4111111111111111", "m4-code-text", "m4-earlier-word")) {
                    assertTrue(shown.none { it.contains(h) }, "nothing hidden stands before a press: $h")
                }
                (page.single { it.id == IphoneItemRows.BACK } as IphoneRow.Back).tap.press(emptyMap())
                assertNull(m.itemOnShow.value, "the bed: back let go")
            }
        }
        val c = api.counts
        // The one-time code is read at each build of a page that has one; nothing else that is hidden is.
        assertEquals(listOf(0, 0, 0), listOf(c.reveals, c.histories, c.previous), "no secret or history was asked for")
        assertEquals(emptyList(), api.fake.fakeContent?.recordedUses.orEmpty(), "nothing was revealed")
        crashes.none()
    }

    /** Attack: back loses the search or the query, a second entry opens the first page, or an unknown id is held. */
    @Test
    fun backReturnsToTheListAsItWas() {
        val b = Bed()
        b.seedThree()
        b.screens.rows
        b.screens.typed(IphoneVaultRows.SEARCH, "Ba")
        assertEquals("Ba", b.state().query, "the bed: searched")
        val r0 = b.state().revision
        b.open(b.login)
        assertEquals("Ba", b.state().query, "the page keeps the query")
        b.back()
        assertNull(b.m.itemOnShow.value, "back lets go")
        val l = b.screens.rows
        assertTrue(IphoneVaultRows.ITEMS in b.ids(l) && IphoneVaultRows.SEARCH in b.ids(l), "the list stands again")
        assertTrue(b.ids(l).none { it.startsWith("vault.item.") }, "no page")
        b.screens.rows
        assertEquals("Ba", b.screens.form.echoed(IphoneVaultRows.SEARCH), "the search text as it was")
        assertEquals("Ba", b.state().query, "the query as it was")
        assertEquals(r0, b.state().revision, "the query was never changed")
        b.screens.typed(IphoneVaultRows.SEARCH, "")
        val all = b.screens.rows
        assertEquals(3, b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, all).entries.size)

        val c = b.open(b.card)
        assertEquals("Travel", b.row<IphoneRow.Title>(IphoneItemRows.NAME, c).text.shown(), "another entry, another page")
        b.back(c)
        b.screens.actions.openItem("not-an-item")
        assertNull(b.m.itemOnShow.value, "an unknown id holds nothing")
        assertTrue(b.ids(b.screens.rows).none { it.startsWith("vault.item.") })
        b.k.crashes.none()
    }

    private fun holdsNoItem(b: Bed, what: String) {
        assertNull(b.m.itemOnShow.value, "$what: the model holds no item")
        assertNull(b.screens.actions.itemOnShow, "$what: none handed")
        assertTrue(b.ids(b.screens.rows).none { it.startsWith("vault.item.") }, "$what: no page")
    }

    /** Attack: a lock, a sign-out or the server's end keeps the item, the next opening shows its page, or a kept tap acts there. */
    @Test
    fun anEndOfTheOpeningLetsGoOfTheItem() {
        for (how in listOf("press", "idle", "signOut", "serverEnd")) {
            val b = Bed()
            b.seedThree()
            val keptEntry = b.entry(b.login)
            val page = b.open(b.login)
            assertNotNull(b.m.itemOnShow.value, "$how: the bed: open")
            val keptBack = b.row<IphoneRow.Back>(IphoneItemRows.BACK, page)
            when (how) {
                "press" -> b.row<IphoneRow.Press>(IphoneVaultRows.LOCK, page).tap.press(emptyMap())
                "idle" -> {
                    b.k.clock.now += IphoneTrustModel.DEFAULT_AUTO_LOCK_MS + 1
                    b.m.tick()
                }
                "signOut" -> b.m.run({ signOut() })
                else -> b.k.fake.script.sessionEndedByServer()
            }
            b.seen()
            assertTrue(b.k.api.snapshot.phase != AppPhase.UNLOCKED, "$how: ended")
            holdsNoItem(b, how)
            if (how == "press" || how == "idle") {
                b.unlock()
                keptEntry.tap.press(emptyMap())
                keptBack.tap.press(emptyMap())
                assertNull(b.m.itemOnShow.value, "$how: kept taps hold nothing")
                val l = b.screens.rows
                assertTrue(IphoneVaultRows.ITEMS in b.ids(l), "$how: the list stands")
                keptEntry.tap.press(emptyMap())
                holdsNoItem(b, "$how, after the list")
            }
            b.k.crashes.none()
        }
    }

    /** Attack: a page outlives its item, or keeps the name it was opened with. */
    @Test
    fun thePageFollowsTheItemAtTheEngine() {
        val b = Bed()
        b.seedThree()
        b.open(b.login)
        b.k.crashes.scope.launch { b.fake().deleteItem(b.login) }
        assertNull(b.fake().itemDetail(b.login), "the bed: deleted")
        val l = b.screens.rows
        assertTrue(IphoneVaultRows.ITEMS in b.ids(l), "the vault's list")
        assertTrue(b.ids(l).none { it.startsWith("vault.item.") }, "no page")
        assertNull(b.m.itemOnShow.value, "the model holds no item")

        b.open(b.note)
        b.parts.clear()
        b.k.crashes.scope.launch { b.fake().saveNote(b.note, NoteInput("Plans later", "k9-note-body", false), null) }
        assertEquals("Plans later", b.fake().itemDetail(b.note)?.name, "the bed: renamed")
        assertTrue(IphoneScreenPart.CONTENT_STATE in b.parts, "a part moved: ${b.parts}")
        assertEquals("Plans later", b.row<IphoneRow.Title>(IphoneItemRows.NAME, b.screens.rows).text.shown())
        b.k.crashes.none()
    }

    /** Attack: an entry or the back row is pressable while busy, or the page covers one of the account's own screens. */
    @Test
    fun busyAndTheAccountsScreens() {
        val b = Bed()
        b.seedThree()
        val s = b.k.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val list = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertTrue(b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, list).entries.none { it.enabled }, "busy: no entry enabled")
        val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.row<IphoneRow.Many>(IphoneVaultRows.ITEMS, free).entries.all { it.enabled }, "free: every entry enabled")
        b.screens.actions.openItem(b.login)
        val page = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertFalse(b.row<IphoneRow.Back>(IphoneItemRows.BACK, page).enabled, "busy: back not enabled")
        val freePage = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.row<IphoneRow.Back>(IphoneItemRows.BACK, freePage).enabled, "free: back enabled")

        var covered = 0
        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val now = c.k.api.snapshot
            val content = c.k.fake.fakeContent ?: continue
            if (now.phase != AppPhase.UNLOCKED || now.account == null || drawsOpenVault(c.m.placeOf(now), now)) continue
            val id = content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "x")
            c.screens.actions.openItem(id)
            assertTrue(c.ids(c.screens.rows).none { it.startsWith("vault.") }, "$scene: an account's screen, no page")
            covered++
        }
        assertTrue(covered > 0, "the bed: a scene with an account's screen")
    }

    /** Attack: a scene builds no list, a view-only item does not say so, or a shared vault's item does not name it. */
    @Test
    fun everySceneBuildsAndTheKindLineSaysWhatAndroidSays() {
        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val content = c.k.fake.fakeContent
            if (content != null && c.k.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "x")
                c.screens.actions.openItem(id)
            }
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertTrue(c.ids(l).none { it.startsWith("drawFailed") }, "$scene: built")
        }

        val b = Bed()
        val f = b.fake()
        f.addSharedVault("shared-1", "Team", VaultAccess.ROLE_READER, VaultStanding.VERIFIED)
        val shared = f.seedNote("shared-1", "Roster", "x")
        assertFalse(assertNotNull(f.itemDetail(shared)).editable, "the bed: view only")
        val l = b.open(shared)
        val line = b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).line.shown()
        assertEquals(kindLine(b, shared), line)
        assertEquals("R", b.row<IphoneRow.Header>(IphoneItemRows.KIND, l).initial)
        assertEquals(words(IphonePlaceholder.KIND_NOTE) + " · Team · " + words(IphonePlaceholder.ITEM_VIEW_ONLY), line)
        b.back(l)

        val old = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "card", name = "Old", card = CardData(cardholderName = "R K", number = "4111111111111111", expMonth = "01", expYear = "2020", postalCode = "K9 1AA")))
        val c = b.open(old)
        assertTrue(assertNotNull(b.m.content.value?.cardExpiry(old)).expired, "the bed: expired")
        assertEquals(
            listOf(
                IphoneItemRows.BACK, IphoneItemRows.NAME, IphoneItemRows.KIND, IphoneItemRows.CARDHOLDER, IphoneItemRows.CARDHOLDER + ".value",
                IphoneItemRows.CARDHOLDER + ".copy." + old, IphoneItemRows.EXPIRY, IphoneItemRows.EXPIRY + ".value", IphoneItemRows.EXPIRY + ".copy." + old,
                IphoneItemRows.EXPIRY + ".expired", IphoneItemRows.POSTAL, IphoneItemRows.POSTAL + ".value", IphoneItemRows.POSTAL + ".copy." + old,
                IphoneItemRows.HISTORY_OPEN + "." + old, IphoneItemEditRows.ROOT + "." + old, IphoneItemRows.DELETE + "." + old, IphoneItemRows.MOVE + "." + old, IphoneVaultRows.LOCK,
            ),
            pageIds(b, c),
        )
        assertEquals(words(IphonePlaceholder.ITEM_CARDHOLDER), b.field(IphoneItemRows.CARDHOLDER, c).label.shown())
        assertEquals("R K", fieldValue(b.all(c), IphoneItemRows.CARDHOLDER + ".value"))
        assertEquals(words(IphonePlaceholder.ITEM_EXPIRED), b.row<IphoneRow.Line>(IphoneItemRows.EXPIRY + ".expired", c).text.shown())
        assertEquals(words(IphonePlaceholder.ITEM_POSTAL_CODE), b.field(IphoneItemRows.POSTAL, c).label.shown())
        assertEquals("K9 1AA", fieldValue(b.all(c), IphoneItemRows.POSTAL + ".value"))
        b.k.crashes.none()
    }
}
