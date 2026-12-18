package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings, then Password health from Settings' first section, then a login's page from the offer for that login, then
 * the login's editor: the editor stands inside Settings' sheet, with its Cancel and its Save in the bar as an editor's
 * own, over the vault's list with every shown value hidden. A lock, a sign-out, and the server's policy removing this
 * device's copy, each while that editor stands: nothing of the editor, of the login's page, of Settings or of the sheet
 * stands after it.
 */
class IphoneSettingsPagesEditorTest {
    /**
     * The fake, handing its open content with a health view whose offer for a login that refuses its password is
     * [offer] while health is open; its content can be handed as a new instance over the same vault, as a composition with
     * no lock between is.
     */
    private class Offering(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var offer: HealthOfferView? = null
        private var handed: Content? = null

        /** The next read of [content] hands a new content over the same vault. */
        fun recompose() {
            handed = null
        }

        /** The content handed now tells its listeners its state again. */
        fun hand() {
            handed?.hand()
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.withHealth(if (open) view() else null)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.withHealth(if (open) view() else null)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override fun openHealth() {
                open = true
                hand()
            }

            override fun closeHealth() {
                open = false
                hand()
            }

            override fun refreshHealth() = Unit
        }

        fun view(): HealthView = HealthView(
            HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null,
        ).copy(offerBad = offer)

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** A road away from the open vault's pages, as the person or the engine takes it. */
    private class Road(val what: String, val take: (SheetBed, Offering) -> Unit)

    private val roads = listOf(
        Road("a lock") { b, _ ->
            b.lock()
            nothingHeld(b, "a lock, while locked")
            b.unlock()
        },
        Road("a sign-out") { b, _ -> b.signOutNow() },
        Road("the policy's removal of the copy") { b, api ->
            val before = b.m.content.value
            b.fake.script.policyCopyRemoved(notSent = 0)
            api.recompose()
            b.seen()
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: the account goes on")
            assertNotNull(b.api.snapshot.policyWipe, "the bed: the policy's notice")
            assertNotSame(before, b.m.content.value, "the bed: a new content over the same vault")
        },
    )

    private companion object {
        fun ContentState.withHealth(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        /** No Settings, no page of its first section, no item's page and no editor is held or on show, and no sheet is drawn. */
        fun nothingHeld(b: SheetBed, what: String) {
            assertFalse(b.m.settingsHeld, "$what: no Settings held")
            assertFalse(b.m.sharingHeld, "$what: no Sharing page held")
            assertFalse(b.m.settingsOnShow() || b.m.sharingOnShow() || b.m.healthOnShow() || b.m.importSourceOnShow(), "$what: no page on show")
            assertNull(b.m.itemOnShow.value, "$what: no item's page and no editor")
            assertNull(b.m.addingItem, "$what: no new item's editor")
            b.noSheet(what)
        }
    }

    /** The bed: Settings, Password health from its first section, the offer's Open the item, then the login's Edit. The editor's root. */
    private fun editorInsideSettings(b: SheetBed, api: Offering): String {
        b.settings()
        b.tap(IphoneVaultRows.SETTINGS_PAGES_HEALTH)
        assertTrue(b.m.healthOnShow(), "the bed: Password health inside Settings")
        api.offer = HealthOfferView(b.login, "Bank")
        api.hand()
        b.seen()
        b.tap("${IphoneHealthRows.OFFER_BAD_OPEN}.${b.login}")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the bed: the login's page")
        assertFalse(b.m.healthOnShow(), "the bed: Password health left")
        assertTrue(b.m.settingsOnShow(), "the bed: Settings held under the login's page")
        b.inSheet(SheetKeys.SETTINGS, "the login's page")
        b.tap(SheetKeys.EDIT_ROOT + b.login)
        val editor = assertNotNull(b.m.itemOnShow.value?.editor, "the bed: the login's editor")
        return SheetKeys.EDIT_ROOT + editor.number
    }

    /** Attack: the editor drawn in its own sheet over Settings, its Cancel or Save out of the bar, or the base showing a value. */
    @Test
    fun theLoginsEditorStandsInsideSettingsSheetWithCancelAndSaveInTheBar() {
        var made: Offering? = null
        val b = SheetBed(wrap = { f -> Offering(f).also { made = it } })
        val api = assertNotNull(made, "the bed: the engine")
        val root = editorInsideSettings(b, api)
        val base = b.inSheet(SheetKeys.SETTINGS, "the editor")
        assertTrue(b.m.settingsOnShow(), "Settings still held under the editor")
        assertTrue("$root.save" in b.ids(), "the editor is the sheet's page: ${b.ids()}")

        val cancel = assertIs<IphoneRow.Back>(b.row("$root.back"), "Cancel")
        assertEquals<IphoneBarRole?>(IphoneBarRole.CANCEL, cancel.barRole, "Cancel, as the cancellation action")
        assertEquals(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(cancel.label, "Cancel").placeholder, "the words Cancel")
        assertTrue(cancel.enabled, "Cancel enabled")
        assertEquals(1, b.rows().count { it is IphoneRow.Back }, "one way out")
        val save = b.press("$root.save")
        assertEquals<IphoneBarRole?>(IphoneBarRole.CONFIRM, save.barRole, "Save, as the confirmation action")
        assertEquals(IphonePressPlace.BAR_TRAILING, save.place, "Save at the trailing edge")
        assertEquals(IphonePlaceholder.ITEM_SAVE, assertIs<IphoneText.Ph>(save.label, "Save").placeholder, "the words Save")
        val bar = b.rows().filter { it is IphoneRow.Press && it.place != IphonePressPlace.LIST }.map { it.id }
        assertEquals(listOf("$root.save"), bar, "Save, alone in the bar")

        val under = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in under && IphoneVaultRows.ITEMS in under, "the base is the vault's list: $under")
        assertTrue(under.none { it.startsWith("$root.") || it.startsWith("vault.settings.") }, "no row of the editor or of Settings in the base: $under")
        assertFalse(sheetWords(b.rows(base)).any { SheetKeys.PASSWORD in it }, "the base shows no password")
        b.crashes.none()
    }

    /** [road] taken while the login's editor stands inside Settings' sheet. */
    private fun letGo(road: Road) {
        val what = road.what
        var made: Offering? = null
        val b = SheetBed(wrap = { f -> Offering(f).also { made = it } })
        val api = assertNotNull(made, "the bed: the engine")
        val root = editorInsideSettings(b, api)
        b.inSheet(SheetKeys.SETTINGS, "$what: the bed: the editor")
        road.take(b, api)
        nothingHeld(b, what)
        if (b.api.snapshot.phase == AppPhase.UNLOCKED) {
            val ids = b.ids()
            assertTrue(IphoneVaultRows.ITEMS in ids, "$what: the list stands: $ids")
            assertTrue(ids.none { it.startsWith("$root.") || it.startsWith(SheetKeys.EDIT_ROOT) }, "$what: nothing of the editor drawn: $ids")
            assertFalse(IphoneItemRows.BACK in ids, "$what: no item's page drawn: $ids")
            assertFalse(IphoneVaultRows.SETTINGS_TITLE in ids, "$what: Settings is not drawn: $ids")
            assertNull(assertNotNull(b.m.content.value, "$what: the vault is open").state.health, "$what: no health view open")
        } else {
            assertNull(b.m.content.value, "$what: no content handed")
        }
        b.crashes.none()
    }

    /** Attack: the login's editor, opened inside Settings' sheet, or Settings under it, held over a lock. */
    @Test
    fun nothingOfTheEditorInsideSettingsOutlivesALock() = letGo(roads[0])

    /** Attack: the login's editor, opened inside Settings' sheet, or Settings under it, held over a sign-out. */
    @Test
    fun nothingOfTheEditorInsideSettingsOutlivesASignOut() = letGo(roads[1])

    /** Attack: the login's editor, opened inside Settings' sheet, or Settings under it, held over the policy's removal of the copy. */
    @Test
    fun nothingOfTheEditorInsideSettingsOutlivesTheCopysRemoval() = letGo(roads[2])
}
