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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with [items] in place of its own list, all else as it was. */
private fun withItems(s: ContentState, items: List<ItemSummary>): ContentState = ContentState(
    revision = s.revision, items = items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/**
 * The engine's fake whose content's state lists [summaries] in place of its own items where they are set (summaries the
 * engine itself never makes, such as a card whose last four is empty); one wrapper per content of the engine.
 */
private class SummariesInPlace(val inner: FakeAppApi) : AppApi by inner {
    var summaries: List<ItemSummary>? = null
    private var handed: InPlace? = null

    inner class InPlace(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = summaries?.let { withItems(within.state, it) } ?: within.state
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            val h = handed
            return if (h != null && h.within === c) h else InPlace(c).also { handed = it }
        }
}

/** A card's line in the vault list: drawn with its marks, said by a screen reader in words. */
class IphoneListCardSpokenTest {
    private class Bed {
        val crashes = Crashes()
        val api = SummariesInPlace(fake(FakeScene.LOCKED))
        val m = model(api, crashes)

        init {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
        }

        val screens = IphoneScreens(m, crashes.scope, {})

        fun content(): FakeVaultContent = assertNotNull(api.inner.fakeContent, "the bed: the vault is open")

        fun summaries(): List<ItemSummary> = assertNotNull(api.content, "the bed: a content").state.items

        fun entries(): List<IphoneEntry> {
            val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            return assertIs<IphoneRow.Many>(all.single { it.id == IphoneVaultRows.ITEMS }, "the items' row").entries
        }

        fun entry(itemId: String): IphoneEntry = entries().single { it.id == itemId }
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    /** The words a screen reader says for a card with a known network. */
    private fun knownSaid(network: String, last: String): String =
        IphoneText.ph(IphonePlaceholder.ITEM_CARD_IDENTITY_SPOKEN, network, last).shown()

    /** The words a screen reader says for a card whose network is not known. */
    private fun unknownSaid(last: String): String = IphoneText.ph(IphonePlaceholder.ITEM_CARD_IDENTITY_UNKNOWN_SPOKEN, last).shown()

    private fun card(id: String, brand: String?, last: String?, pending: Boolean = false, shared: Boolean = false, vaultName: String? = null) =
        ItemSummary(
            itemId = id, name = "Card $id", type = "card", username = null, host = null, favorite = false, hasTotp = false,
            pendingSync = pending, vaultId = if (shared) "shared-one" else FakeVaultContent.PERSONAL_VAULT_ID,
            vaultName = vaultName, sharedVault = shared, cardBrand = brand, cardLastFour = last,
        )

    @Test
    fun aCardWithANetworkKeepsItsDrawnLineAndIsSaidWithItsNetworkAndLastFour() {
        val b = Bed()
        val id = b.content().seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
        val summary = b.summaries().single { it.itemId == id }
        assertEquals("Visa", summary.cardBrand, "the bed: the network is known")
        assertEquals("4242", summary.cardLastFour, "the bed: the last four")
        val e = b.entry(id)
        assertEquals("Visa ••4242", e.detail?.shown(), "the drawn line keeps the network, a space, two dots and the last four")
        assertEquals(knownSaid("Visa", "4242"), e.spoken?.shown(), "the spoken line names the network and the last four")
        b.crashes.none()
    }

    @Test
    fun aCardWithNoKnownNetworkIsSaidWithItsLastFour() {
        val b = Bed()
        val id = b.content().seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Store", "9999000011117777", "01", "2030")
        val summary = b.summaries().single { it.itemId == id }
        assertNull(summary.cardBrand, "the bed: no network is known")
        val e = b.entry(id)
        assertEquals("\u2022\u2022" + "7777", e.detail?.shown(), "the drawn line is two dots and the last four: the tile says the kind")
        assertEquals(IphoneEntryKind.CARD, e.kind, "the kind is the tile's")
        assertEquals(unknownSaid("7777"), e.spoken?.shown())
        b.crashes.none()
    }

    @Test
    fun aCardWithNoLastFourHasNoSpokenLine() {
        val b = Bed()
        val none = b.content().seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Blank", "", "01", "2030")
        assertNull(b.summaries().single { it.itemId == none }.cardLastFour, "the bed: no last four")
        assertNull(b.entry(none).spoken, "no last four: nothing in place of the drawn line")

        val c = Bed()
        c.api.summaries = listOf(card("empty", "Visa", ""), card("absent", "Visa", null))
        assertNull(c.entry("empty").spoken, "an empty last four: no spoken line")
        assertNull(c.entry("absent").spoken, "no last four at all: no spoken line")
        assertNull(c.entry("empty").detail, "no second line: the card's kind is the tile's, never its words")
        assertEquals(IphoneEntryKind.CARD, c.entry("empty").kind, "the tile says the card")
        b.crashes.none()
        c.crashes.none()
    }

    @Test
    fun aLoginAndANoteHaveNoSpokenLine() {
        val b = Bed()
        val login = b.content().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "member-a", "k9-unseen-word", "https://bank.example")
        val note = b.content().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        assertNull(b.entry(login).spoken, "a login is heard as drawn")
        assertNull(b.entry(note).spoken, "a note is heard as drawn")
        assertEquals("member-a", b.entry(login).detail?.shown(), "the bed: the login's line")
        b.crashes.none()
    }

    @Test
    fun aWaitingCardOfASharedVaultIsSaidInWordsWithTheWaitAndTheVaultInTheirOwnFields() {
        val b = Bed()
        b.api.summaries = listOf(card("waits", "Mastercard", "5100", pending = true, shared = true, vaultName = "Family"))
        val e = b.entry("waits")
        assertEquals("Mastercard \u2022\u2022" + "5100", e.detail?.shown(), "the drawn line is the card's own part alone")
        assertEquals(knownSaid("Mastercard", "5100"), e.spoken?.shown(), "only the card's own part, in words")
        assertTrue(e.waiting, "the wait is the entry's own mark")
        assertEquals(words(IphonePlaceholder.ITEM_WAITING), e.waitingSaid?.shown(), "and is heard in its existing words")
        assertEquals("Family", e.mark?.shown(), "the vault stands at the right")
        for (line in listOfNotNull(e.detail?.shown(), e.spoken?.shown())) {
            assertTrue(!line.contains(words(IphonePlaceholder.ITEM_WAITING)) && !line.contains("Family"), "said once, never also in the line: $line")
        }
        b.crashes.none()
    }

    @Test
    fun inAMixedListNoSpokenLineHoldsADotAndEveryEntryWithoutOneDrawsNoDot() {
        val b = Bed()
        val f = b.content()
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "member-a", "k9-unseen-word", "https://bank.example")
        f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
        f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Store", "9999000011117777", "01", "2030")
        f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Blank", "", "01", "2030")
        f.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-body")
        val entries = b.entries()
        assertEquals(5, entries.size, "the bed: five entries")
        val spoken = entries.mapNotNull { it.spoken?.shown() }
        assertEquals(2, spoken.size, "the bed: the two cards with a last four are said in words")
        assertTrue(spoken.none { it.contains('•') }, "no spoken line holds a dot: $spoken")
        for (e in entries.filter { it.spoken == null }) {
            assertTrue(e.detail?.shown().orEmpty().none { it == '•' }, "heard as drawn, so drawn with no dot: ${e.title.shown()}")
        }
        b.crashes.none()
    }

    @Test
    fun theLastFourAreSaidExactlyAsTheSummaryGivesThem() {
        val b = Bed()
        val id = b.content().seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Short", "407", "01", "2030")
        assertEquals("407", b.summaries().single { it.itemId == id }.cardLastFour, "the bed: three digits")
        assertEquals(knownSaid("Visa", "407"), b.entry(id).spoken?.shown(), "three digits are said as three")

        val c = Bed()
        c.api.summaries = listOf(card("lead", null, "0042"))
        assertEquals(unknownSaid("0042"), c.entry("lead").spoken?.shown(), "a leading zero is kept")
        b.crashes.none()
        c.crashes.none()
    }
}
