package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with [items] in place of its own list, all else as it was. */
private fun saysMoreItems(s: ContentState, items: List<ItemSummary>): ContentState = ContentState(
    revision = s.revision, items = items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The engine's fake whose content lists [summaries] in place of its own items where they are set. */
private class SaysMoreApi(val inner: FakeAppApi) : AppApi by inner {
    var summaries: List<ItemSummary>? = null
    private var handed: InPlace? = null

    inner class InPlace(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = summaries?.let { saysMoreItems(within.state, it) } ?: within.state
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            val h = handed
            return if (h != null && h.within === c) h else InPlace(c).also { handed = it }
        }
}

/**
 * An entry that says more: the kind its tile shows, the mark at its right, and whether a save of it waits to be
 * sent, each in its own field and never also in its second line; an entry that only says, whose tap never acts; and the
 * head of an item's page.
 */
class IphoneEntrySaysMoreTest {
    private class Bed {
        val crashes = Crashes()
        val api = SaysMoreApi(fake(FakeScene.LOCKED))
        val m = model(api, crashes)

        init {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
        }

        val screens = IphoneScreens(m, crashes.scope, {})

        fun content(): FakeVaultContent = assertNotNull(api.inner.fakeContent, "the bed: the vault is open")

        fun entries(): List<IphoneEntry> {
            val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            return assertIs<IphoneRow.Many>(all.single { it.id == IphoneVaultRows.ITEMS }, "the items' row").entries
        }

        fun entry(itemId: String): IphoneEntry = entries().single { it.id == itemId }
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    private val kindWords = listOf(IphonePlaceholder.KIND_LOGIN, IphonePlaceholder.KIND_CARD, IphonePlaceholder.KIND_NOTE, IphonePlaceholder.KIND_OTHER)

    private fun item(
        id: String,
        type: String,
        username: String? = null,
        host: String? = null,
        pending: Boolean = false,
        shared: Boolean = false,
        vaultName: String? = null,
    ) = ItemSummary(
        itemId = id, name = "Item $id", type = type, username = username, host = host, favorite = false, hasTotp = false,
        pendingSync = pending, vaultId = if (shared) "shared-one" else FakeVaultContent.PERSONAL_VAULT_ID,
        vaultName = vaultName, sharedVault = shared, cardBrand = null, cardLastFour = null,
    )

    // ---- the vault list ----

    /** Attack: a kind word left in the second line, a card or a note drawn as a login, or a kind heard by no words. */
    @Test
    fun eachItemCarriesItsKindAndNoSecondLineSaysAKindWord() {
        val b = Bed()
        val f = b.content()
        val login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "member-a", "k9-unseen-word", "https://bank.example")
        val card = f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
        val note = f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        assertEquals(IphoneEntryKind.LOGIN, b.entry(login).kind)
        assertEquals(IphoneEntryKind.CARD, b.entry(card).kind)
        assertEquals(IphoneEntryKind.NOTE, b.entry(note).kind)
        assertEquals(IphonePlaceholder.KIND_LOGIN, assertIs<IphoneText.Ph>(b.entry(login).kindSaid).placeholder)
        assertEquals(IphonePlaceholder.KIND_CARD, assertIs<IphoneText.Ph>(b.entry(card).kindSaid).placeholder)
        assertEquals(IphonePlaceholder.KIND_NOTE, assertIs<IphoneText.Ph>(b.entry(note).kindSaid).placeholder)
        assertNull(b.entry(note).detail, "a note's second line was only its kind: now none")
        for (e in b.entries()) {
            val line = e.detail?.shown().orEmpty()
            for (k in kindWords) assertFalse(line.contains(words(k)), "${e.title.shown()}: no kind word in the second line: $line")
        }
        b.crashes.none()
    }

    /** Attack: an item of a type the app does not know drawn as a login, or said with a kind. */
    @Test
    fun anItemOfNoKnownKindHasNoKindAndNoSecondLine() {
        val b = Bed()
        b.api.summaries = listOf(item("odd", "identity"), item("bare", "login"))
        val odd = b.entry("odd")
        assertEquals(IphoneEntryKind.NONE, odd.kind)
        assertNull(odd.kindSaid, "no kind: nothing said for the tile")
        assertNull(odd.detail, "its kind's words were its only line")
        val bare = b.entry("bare")
        assertEquals(IphoneEntryKind.LOGIN, bare.kind)
        assertNull(bare.detail, "a login with no username and no address: no second line, never the word Login")
        b.crashes.none()
    }

    /** Attack: the shared vault's name in the second line, a personal item marked, or a nameless shared vault unmarked. */
    @Test
    fun aSharedItemsVaultIsItsMarkAndAPersonalItemHasNone() {
        val b = Bed()
        b.api.summaries = listOf(
            item("named", "login", username = "member-a", shared = true, vaultName = "Family"),
            item("nameless", "login", username = "member-b", shared = true, vaultName = " "),
            item("own", "login", username = "member-c"),
        )
        val named = b.entry("named")
        assertEquals("Family", assertIs<IphoneText.Plain>(named.mark).text)
        assertEquals("member-a", named.detail?.shown(), "the second line is the username alone")
        assertEquals(IphonePlaceholder.LIST_SHARED_VAULT, assertIs<IphoneText.Ph>(b.entry("nameless").mark).placeholder, "no name held: the existing words")
        assertNull(b.entry("own").mark, "the personal vault: no mark")
        b.crashes.none()
    }

    /** Attack: a waiting save unmarked, marked by new words, said twice, or a sent item marked as waiting. */
    @Test
    fun aWaitingItemIsMarkedAndHeardInTheExistingWords() {
        val b = Bed()
        b.api.summaries = listOf(item("waits", "login", username = "member-a", pending = true), item("sent", "login", username = "member-b"))
        val waits = b.entry("waits")
        assertTrue(waits.waiting)
        assertEquals(IphonePlaceholder.ITEM_WAITING, assertIs<IphoneText.Ph>(waits.waitingSaid).placeholder)
        assertEquals("Not on the server yet", assertNotNull(waits.waitingSaid).shown())
        assertEquals("member-a", waits.detail?.shown(), "the wait is not in the second line")
        val sent = b.entry("sent")
        assertFalse(sent.waiting)
        assertNull(sent.waitingSaid)
        b.crashes.none()
    }

    /** Attack: an item's entry that only says, so that a tap on it opens nothing. */
    @Test
    fun anItemsEntryStillActs() {
        val b = Bed()
        val login = b.content().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "member-a", "k9-unseen-word", "https://bank.example")
        val e = b.entry(login)
        assertTrue(e.acts && e.enabled, "the list's entry acts")
        e.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(login, b.m.itemOnShow.value?.itemId, "its tap opens its item")
        b.crashes.none()
    }

    // ---- the entry itself ----

    /** Attack: a kind mapped wrongly, or a kind of no words said. */
    @Test
    fun theKindOfATypeAndItsWords() {
        assertEquals(IphoneEntryKind.LOGIN, IphoneEntryKind.of("login"))
        assertEquals(IphoneEntryKind.CARD, IphoneEntryKind.of("card"))
        assertEquals(IphoneEntryKind.NOTE, IphoneEntryKind.of("note"))
        for (t in listOf("identity", "", "Login", null)) assertEquals(IphoneEntryKind.NONE, IphoneEntryKind.of(t), "$t")
        assertEquals("Login", IphoneEntryKind.LOGIN.said?.shown())
        assertEquals("Card", IphoneEntryKind.CARD.said?.shown())
        assertEquals("Secure note", IphoneEntryKind.NOTE.said?.shown())
        assertNull(IphoneEntryKind.NONE.said)
    }

    /** Attack: an entry made the old way that gains a kind, a mark or a wait, or stops acting. */
    @Test
    fun anEntryMadeWithoutTheNewFieldsSaysNoMore() {
        val b = RowsBed()
        val f = b.form
        val acted = ArrayList<String>()
        val l = f.list("says:plain", false, false, false) {
            listOf(f.many("m", listOf(f.entry("m", "a", IphoneText.Plain("a"), null, true) { r -> acted += "a"; r.done() })))
        }
        val e = b.row<IphoneRow.Many>(l, "m").entries.single()
        assertEquals(IphoneEntryKind.NONE, e.kind)
        assertNull(e.mark)
        assertFalse(e.waiting)
        assertNull(e.waitingSaid)
        assertTrue(e.acts)
        e.tap.press(emptyMap())
        assertEquals(listOf("a"), acted)
        b.crashes.none()
    }

    /** Attack: an entry that only says acting at a tap, drawn faded, or offering a tap the form would take. */
    @Test
    fun anEntryThatOnlySaysNeverActsAndIsNotFaded() {
        val b = RowsBed()
        val f = b.form
        val l = f.list("says:shown", false, false, false) {
            listOf(f.many("s", listOf(f.shownEntry("s", "x", IphoneText.Plain("x"), IphoneText.Plain("under"), IphoneEntryKind.CARD, IphoneText.Plain("mark")))))
        }
        val e = b.row<IphoneRow.Many>(l, "s").entries.single()
        assertFalse(e.acts)
        assertTrue(e.enabled, "drawn as it is, never faded")
        assertEquals(IphoneEntryKind.CARD, e.kind)
        assertEquals("mark", e.mark?.shown())
        assertEquals("under", e.detail?.shown())
        assertFalse(e.waiting)
        val before = b.m.wentWrong.value
        e.tap.press(emptyMap())
        assertEquals(before, b.m.wentWrong.value, "the tap does nothing, and nothing went wrong")
        b.crashes.none()
    }

    // ---- the page's head ----

    /** Attack: the head's initial cut inside a character, taken from the space before the name, or blank. */
    @Test
    fun theHeadsInitialIsTheNamesFirstCharacterInCapitals() {
        assertEquals("B", IphoneItemRows.initial("bank"))
        assertEquals("B", IphoneItemRows.initial("  bank "))
        assertEquals("\u00C9", IphoneItemRows.initial("\u00E9cole"))
        assertEquals("\uD83D\uDD11", IphoneItemRows.initial("\uD83D\uDD11 keys"), "a character of two units kept whole")
        assertEquals("\u00B7", IphoneItemRows.initial(""))
        assertEquals("\u00B7", IphoneItemRows.initial("   "))
    }

    /** Attack: the gallery missing an entry's kind, mark or wait, or a head of any kind, so the app never draws it. */
    @Test
    fun theGalleryShowsEveryKindAMarkAWaitAndAHeadOfEachKind() {
        val b = RowsBed()
        val rows = b.all(b.screens.gallery(5))
        val entries = assertIs<IphoneRow.Many>(rows.single { it.id == "lists.many" }).entries
        assertEquals(IphoneEntryKind.entries.toSet(), entries.map { it.kind }.toSet())
        assertTrue(entries.any { it.mark != null } && entries.any { it.mark == null })
        assertTrue(entries.any { it.waiting } && entries.any { !it.waiting })
        val heads = rows.filterIsInstance<IphoneRow.Header>()
        assertEquals(IphoneEntryKind.entries, heads.map { it.kind })
        for (h in heads) assertTrue(h.line is IphoneText.Plain && h.initial.isNotBlank(), h.id)
    }
}
