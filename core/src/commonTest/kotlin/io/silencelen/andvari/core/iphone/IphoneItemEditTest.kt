package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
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
 * The item's editor on the iPhone, opened and left: offered where Android offers it, standing in place of the item's
 * page with its own number in every id, changing nothing in the item, asking before it is left, and let go with
 * whatever lets go of the item.
 */
class IphoneItemEditTest {
    /** The fake with its ask, whose content can show an item under another name or kind, as view only, or not at all. */
    private class Changing(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val viewOnly = HashSet<String>()
        val names = HashMap<String, String>()
        val kinds = HashMap<String, String>()
        val gone = HashSet<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String): ItemDetail? {
                if (itemId in gone) return null
                val d = inner.itemDetail(itemId) ?: return null
                val named = names[itemId]?.let { d.copy(name = it) } ?: d
                val kind = kinds[itemId]?.let { named.copy(type = it) } ?: named
                return if (itemId in viewOnly) kind.copy(editable = false) else kind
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
        val api = Changing(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        var login = ""
        var card = ""
        var note = ""
        var other = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example"))))
            card = f.seedCard(v, "Visa", "4111111111111111", "12", "2031")
            note = f.seedNote(v, "Plans", "k7-note-text")
            other = f.seedLogin(v, "Passport", "rowan-p", "k7-third-word", "")
            api.kinds[other] = "identity"
            // These cases are of the editor's opening and leaving, not of the ask (IphoneOneRoadTest has those): it is off.
            api.fake.askOff()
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

        /** The editor standing now; null for none. */
        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** A tap of the Edit press of [item]'s page: the number of the editor it opened. */
        fun edit(item: String): Long {
            press("$EDIT$item").tap.press(emptyMap())
            return assertNotNull(editor(), "the bed: an editor stands").number
        }

        fun back(n: Long): IphoneRow.Back = assertIs(row("$EDIT$n.back"))

        /** The leaving question of the editor [n] on show; null for none. */
        fun leaveAsk(n: Long): IphoneRow.Ask? = rows().filter { it.id == "$EDIT$n.leave.ask" }.let {
            assertTrue(it.size <= 1, "one question at most")
            it.singleOrNull()?.let { r -> assertIs<IphoneRow.Ask>(r) }
        }

        fun nameStart(n: Long): IphoneStartTap = assertNotNull(assertIs<IphoneRow.Input>(row("$EDIT$n.name")).start, "a start")

        fun detail(item: String): ItemDetail = assertNotNull(fake().itemDetail(item), "the bed: the item stands")

        fun password(item: String): String? = fake().revealSecret(item, SecretField.PASSWORD)

        /** The ids of the item's page, nothing of the vault around it. */
        fun pageIds(): List<String> = ids().filter { it.startsWith(ITEM) }
    }

    private companion object {
        const val ITEM = "vault.item."
        const val EDIT = "vault.item.edit."
        const val DELETE = "vault.item.delete."
        const val DELETE_ASK = "vault.item.delete.ask"
    }

    private fun ph(t: IphoneText): IphoneText.Ph = assertIs(t)

    /**
     * The rows of a login's editor: after the name, its four fields with the kept password's Show press and then the
     * Generate press under the password, and the notes (this login holds no one-time key and no notes: neither is kept).
     */
    private fun editorIds(n: Long) = listOf("$EDIT$n.back", "$EDIT$n.title", "$EDIT$n.name", "$EDIT$n.username", "$EDIT$n.password", "$EDIT$n.password.show", "$EDIT$n.generate", "$EDIT$n.address", "$EDIT$n.totp", "$EDIT$n.notes", "$EDIT$n.save")

    private fun askIds(n: Long) = listOf("$EDIT$n.leave.ask", "$EDIT$n.leave.ask.line", "$EDIT$n.leave.yes", "$EDIT$n.leave.keep")

    // ---- 1. offered where Android offers it ----

    /** Attack: Edit offered on a view-only item, a stopped server or sync, another kind, or the call opening one there. */
    @Test
    fun editIsOfferedOnlyWhereAndroidOffersIt() {
        val b = Bed()
        for (item in listOf(b.login, b.card, b.note)) {
            if (b.m.itemOnShow.value != null) b.actions.closeItem()
            b.open(item)
            val ids = b.ids()
            val at = ids.indexOf("$EDIT$item")
            assertTrue(at > 0, "$item: the Edit press")
            assertEquals("$DELETE$item", ids.getOrNull(at + 1), "$item: directly before the Delete press")
            val p = b.press("$EDIT$item")
            assertEquals<IphonePressPlace>(IphonePressPlace.BAR_TRAILING, p.place, "$item: at the trailing edge of the bar")
            assertEquals<IphoneBarRole?>(IphoneBarRole.PRIMARY, p.barRole, "$item: drawn as its words")
            assertEquals<IphonePressStyle>(IphonePressStyle.SECOND, p.style, "$item: the bar's Edit, in the regular weight")
            assertEquals(IphonePlaceholder.ITEM_EDIT_BUTTON, ph(p.label).placeholder, "$item: the Edit word")
            assertTrue(p.enabled, "$item: enabled")
            assertNull(b.editor(), "$item: no editor yet")
        }
        b.actions.closeItem()

        fun refused(bed: Bed, item: String, what: String) {
            assertTrue(bed.ids().none { it.startsWith(EDIT) }, "$what: no Edit press")
            bed.actions.openItemEditor(item)
            assertNull(bed.editor(), "$what: the call opens nothing")
            assertTrue(bed.ids().none { it.startsWith(EDIT) }, "$what: nothing of an editor drawn")
        }

        b.open(b.other)
        assertTrue(b.ids().contains("$DELETE${b.other}"), "the bed: another kind may be deleted")
        refused(b, b.other, "another kind")

        val viewOnly = Bed()
        viewOnly.api.viewOnly += viewOnly.login
        viewOnly.open(viewOnly.login)
        refused(viewOnly, viewOnly.login, "view only")

        val stopped = Bed()
        stopped.open(stopped.login)
        stopped.fake().stopServer()
        stopped.seen()
        assertTrue(assertNotNull(stopped.m.content.value).state.serverStopped, "the bed: the server stopped")
        if (stopped.m.itemOnShow.value == null) stopped.open(stopped.login)
        refused(stopped, stopped.login, "stopped server")

        val halted = Bed()
        halted.open(halted.login)
        halted.fake().failNextWith(ItemFailure.Halted)
        halted.crashes.scope.launch { halted.fake().refresh() }
        halted.seen()
        assertEquals(VaultSyncState.STOPPED, assertNotNull(halted.m.content.value).state.sync, "the bed: sync stopped")
        if (halted.m.itemOnShow.value == null) halted.open(halted.login)
        refused(halted, halted.login, "stopped sync")

        for (bed in listOf(b, viewOnly, stopped, halted)) bed.crashes.none()
    }

    // ---- 2. opening ----

    /** Attack: opening changes the item, leaves a row of the page, mixes numbers, reads the name at the build, or keeps a delete question. */
    @Test
    fun openingDrawsOnlyTheEditorAndChangesNothing() {
        val b = Bed()
        b.open(b.login)
        val before = b.detail(b.login)
        val word = b.password(b.login)
        val page = b.pageIds()
        b.press("$DELETE${b.login}").tap.press(emptyMap())
        assertTrue(b.ids().contains(DELETE_ASK), "the bed: the delete question stands")

        val n = b.edit(b.login)
        assertEquals(before, b.detail(b.login), "opening changes nothing in the item")
        assertEquals(word, b.password(b.login), "opening changes nothing in the item")
        assertEquals(editorIds(n), b.pageIds(), "exactly the editor's rows, one number in every id")
        assertTrue(page.none { it in b.ids() }, "none of the page's own rows stands")
        assertFalse(assertNotNull(b.m.itemOnShow.value).deleteAsked, "opening closes the delete question")
        assertFalse(b.ids().contains(DELETE_ASK), "no delete question drawn")

        val back = b.back(n)
        assertEquals(IphonePlaceholder.ITEM_CANCEL, ph(back.label).placeholder)
        val title = assertIs<IphoneRow.Title>(b.row("$EDIT$n.title"))
        assertEquals(IphonePlaceholder.ITEM_EDIT, ph(title.text).placeholder)
        assertEquals(listOf("login"), ph(title.text).args, "the raw kind, as Android gives it")
        val input = assertIs<IphoneRow.Input>(b.row("$EDIT$n.name"))
        assertEquals(IphoneInputKind.NAME, input.kind)
        assertEquals(IphonePlaceholder.ITEM_NAME, ph(input.label).placeholder)
        assertFalse(input.echo, "not echoed")
        assertTrue(b.ids().none { it.startsWith("$EDIT$n.") && it.endsWith(".notDrawn") }, "no line of a part not drawn")

        val start = b.nameStart(n)
        assertEquals("Bank", start.start(), "the item's present name")
        b.api.names[b.login] = "Bank of the hills"
        assertEquals("Bank of the hills", start.start(), "read from the content at the ask")
        assertEquals(before, b.detail(b.login), "asking changes nothing in the item")
        b.crashes.none()

        val c = Bed()
        c.open(c.card)
        val cn = c.edit(c.card)
        assertEquals(listOf("card"), ph(assertIs<IphoneRow.Title>(c.row("$EDIT$cn.title")).text).args)
        c.crashes.none()
    }

    // ---- 3. its own number ----

    /** Attack: a start, a back, a yes or a keep of one editor reading or acting in the next. */
    @Test
    fun eachEditorHasItsOwnNumber() {
        val b = Bed()
        b.open(b.login)
        val first = b.edit(b.login)
        val oldStart = b.nameStart(first)
        val oldBack = b.back(first)
        oldBack.tap.press(emptyMap())
        val oldAsk = assertNotNull(b.leaveAsk(first), "the bed: the question stands")
        oldAsk.yes.tap.press(emptyMap())
        assertNull(b.editor(), "the bed: the first editor left")

        val second = b.edit(b.login)
        assertNotEquals(first, second, "another number")
        assertNull(oldStart.start(), "a start of the first answers nothing")
        oldBack.tap.press(emptyMap())
        assertNull(b.leaveAsk(second), "a back of the first opens nothing")
        b.actions.askLeaveItemEditor(b.login, first)
        assertNull(b.leaveAsk(second), "the first's back, handed directly, opens nothing")
        assertFalse(assertNotNull(b.editor()).leaveAsked, "no question held")

        b.back(second).tap.press(emptyMap())
        assertNotNull(b.leaveAsk(second), "the bed: the second's question")
        oldAsk.yes.tap.press(emptyMap())
        b.actions.leaveItemEditor(b.login, first)
        assertEquals(second, b.editor()?.number, "the first's yes closes nothing")
        b.actions.keepItemEditor(b.login, first)
        assertNotNull(b.leaveAsk(second), "the first's keep closes nothing")
        assertEquals("Bank", b.nameStart(second).start(), "the second's start answers")
        b.crashes.none()
    }

    // ---- 4. leaving asks first ----

    /** Attack: the back closing at once, the keep dropping the editor, the yes changing the item, or a yes with no question. */
    @Test
    fun leavingAsksFirst() {
        val b = Bed()
        b.open(b.login)
        val before = b.detail(b.login)
        val word = b.password(b.login)
        val page = b.pageIds()
        val n = b.edit(b.login)

        b.actions.leaveItemEditor(b.login, n)
        assertEquals(n, b.editor()?.number, "a yes with no question closes nothing")

        b.back(n).tap.press(emptyMap())
        assertEquals(n, b.editor()?.number, "the back closes nothing")
        assertEquals(editorIds(n) + askIds(n), b.pageIds(), "the question at the editor's end")
        val ask = assertNotNull(b.leaveAsk(n))
        assertFalse(ask.over, "in place")
        assertEquals(IphonePlaceholder.ITEM_DISCARD_TITLE, ph(ask.question).placeholder)
        val line = assertIs<IphoneRow.Line>(ask.body.single())
        assertEquals("$EDIT$n.leave.ask.line", line.id)
        assertEquals(IphonePlaceholder.ITEM_DISCARD_BODY, ph(line.text).placeholder)
        assertEquals(IphoneLineLook.PLAIN, line.look)
        assertEquals(IphonePressStyle.DANGER, ask.yes.style)
        assertEquals(IphonePlaceholder.ITEM_DISCARD, ph(ask.yes.label).placeholder)
        assertEquals(IphonePressStyle.SECOND, ask.no.style)
        assertEquals(IphonePlaceholder.ITEM_KEEP_EDITING, ph(ask.no.label).placeholder)

        ask.no.tap.press(emptyMap())
        assertNull(b.leaveAsk(n), "keep editing takes the question away")
        assertEquals(n, b.editor()?.number, "the same editor stands")
        assertEquals(editorIds(n), b.pageIds())

        b.back(n).tap.press(emptyMap())
        assertNotNull(b.leaveAsk(n)).yes.tap.press(emptyMap())
        assertNull(b.editor(), "the yes closes the editor")
        assertEquals(page, b.pageIds(), "the item's page drawn again")
        assertEquals(before, b.detail(b.login), "the item is unchanged")
        assertEquals(word, b.password(b.login), "the item is unchanged")
        b.crashes.none()
    }

    /** Attack: a secret shown before the editor opened shown again on the page after the editor is left. */
    @Test
    fun openingTheEditorHidesThePagesSecrets() {
        val b = Bed()
        b.open(b.login)
        b.actions.showSecret(b.login, SecretField.PASSWORD)
        assertTrue(assertNotNull(b.m.itemOnShow.value).shown.isNotEmpty(), "the bed: a secret shown")
        val n = b.edit(b.login)
        assertTrue(assertNotNull(b.m.itemOnShow.value).shown.isEmpty(), "opening lets go of the secrets")
        // The editor's own Show of the password holds it for the field alone, never for the page.
        b.press("$EDIT$n.password.show").tap.press(emptyMap())
        assertTrue(b.ids().none { it == "$EDIT$n.password.show" }, "the bed: the editor's Show answered")
        assertTrue(assertNotNull(b.m.itemOnShow.value).shown.isEmpty(), "the editor's Show shows nothing on the page")
        b.back(n).tap.press(emptyMap())
        assertNotNull(b.leaveAsk(n)).yes.tap.press(emptyMap())
        assertNull(b.editor(), "the bed: the editor closed")
        assertTrue(assertNotNull(b.m.itemOnShow.value).shown.isEmpty(), "every secret hidden after leaving")
        b.crashes.none()
    }

    // ---- 5. let go ----

    /** Attack: the editor or its question outliving its item, its opening or the session, or the app away keeping the question. */
    @Test
    fun theEditorIsLetGoWithTheItem() {
        fun bed(what: String, away: (Bed) -> Unit) {
            val b = Bed()
            b.open(b.login)
            val n = b.edit(b.login)
            b.back(n).tap.press(emptyMap())
            assertNotNull(b.leaveAsk(n), "the bed: the question stands")
            away(b)
            b.screens.rows
            assertNull(b.editor(), "$what: the editor goes")
            assertTrue(b.m.itemOnShow.value == null || b.ids().none { it.startsWith(EDIT + n) }, "$what: nothing of it drawn")
            b.crashes.none()
        }
        bed("a lock by the press") { b ->
            b.lock()
            b.unlock()
        }
        bed("a lock by idle time") { b ->
            b.clock.now += b.m.autoLockMs() + 1_000L
            b.m.tick()
            b.seen()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked by idle time")
        }
        bed("the app in the background, which locks") { b ->
            b.m.backgrounded()
            b.seen()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: the background locks")
        }
        bed("a sign-out") { b ->
            b.m.run({ signOut() })
            b.seen()
        }
        bed("a session the server ended") { b ->
            b.api.fake.script.sessionEndedByServer()
            b.seen()
        }
        bed("the model's close") { it.m.close() }
        bed("an item the content no longer has") { b -> b.api.gone += b.login }

        // The app away without a lock: the question goes, the editor stays.
        val b = Bed()
        b.open(b.login)
        val n = b.edit(b.login)
        b.back(n).tap.press(emptyMap())
        b.m.wentAway()
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: away does not lock")
        assertNull(b.leaveAsk(n), "away: the question goes")
        assertEquals(n, b.editor()?.number, "away: the editor stays")
        b.m.returnedToForeground()
        b.seen()
        assertEquals(editorIds(n), b.pageIds(), "back in front: the editor as it was")
        b.crashes.none()
    }

    // ---- 6. the page behind does nothing ----

    /** Attack: a show, a copy or the delete question of the page behind the editor acting while it stands. */
    @Test
    fun thePageBehindTheEditorDoesNothing() {
        val b = Bed()
        b.open(b.login)
        val copy = b.press("${IphoneItemRows.USERNAME}.copy.${b.login}")
        val opening = assertNotNull(b.m.itemOnShow.value).opening
        val n = b.edit(b.login)

        b.actions.showSecret(b.login, SecretField.PASSWORD)
        assertTrue(assertNotNull(b.m.itemOnShow.value).shown.isEmpty(), "a show holds nothing")
        assertNull(copy.tap.clip(), "a kept copy gives nothing")
        val handed = ArrayList<IphoneClip?>()
        b.m.secretToCopy(b.login, opening, SecretField.PASSWORD, "${IphoneItemRows.PASSWORD_ROW}.copy") { handed += it }
        assertEquals(listOf<IphoneClip?>(null), handed, "a copy handed directly gives nothing, once")
        assertNull(b.m.plainToCopy(b.login, opening, { c -> c.itemDetail(b.login)?.username }, "${IphoneItemRows.USERNAME}.copy"), "a copy handed directly gives nothing")
        assertNull(b.m.itemOnShow.value?.copied, "no sign of a copy")
        b.actions.askDeleteItem(b.login)
        assertFalse(assertNotNull(b.m.itemOnShow.value).deleteAsked, "no delete question")
        assertEquals(editorIds(n), b.pageIds(), "nothing of the page drawn")

        b.back(n).tap.press(emptyMap())
        assertNotNull(b.leaveAsk(n)).yes.tap.press(emptyMap())
        assertTrue(b.ids().none { it.startsWith("${IphoneItemRows.PASSWORD_ROW}.hide") || it == DELETE_ASK }, "after leaving: nothing of those calls shows")
        b.crashes.none()
    }

    // ---- 7. ids, scenes and the fault table ----

    /** Attack: an id standing twice, a scene that stops building, or a new call missing the fault table. */
    @Test
    fun idsScenesAndTheFaultTable() {
        val d = Bed()
        val items = assertIs<IphoneRow.Many>(d.row(IphoneVaultRows.ITEMS)).entries.map { it.id }
        assertTrue(items.size in 2..500, "the bed: items to open")
        for (id in items) {
            if (d.m.itemOnShow.value != null) d.actions.closeItem()
            d.open(id)
            assertEquals(d.ids().toSet().size, d.ids().size, "$id: no id twice")
            if (!d.ids().contains("$EDIT$id")) continue
            val n = d.edit(id)
            assertEquals(d.ids().toSet().size, d.ids().size, "$id in the editor: no id twice")
            d.back(n).tap.press(emptyMap())
            assertEquals(d.ids().toSet().size, d.ids().size, "$id with the question: no id twice")
            assertTrue(d.ids().all { it.startsWith("vault.") || it.startsWith("frame.") }, "$id: open-vault ids")
            assertNotNull(d.leaveAsk(n)).yes.tap.press(emptyMap())
            assertNull(d.editor(), "$id: left")
        }
        d.crashes.none()

        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            assertTrue(IphoneScreens(m, c.scope, {}).rows.rows.isNotEmpty(), "$scene builds")
            c.none()
        }

        for (name in listOf("actions.openItemEditor", "actions.askLeaveItemEditor", "actions.keepItemEditor", "actions.leaveItemEditor", "actions.showInItemEditor")) {
            assertEquals(1, faultRows.count { it.name == name }, "$name stands in the fault table")
        }
    }
}
