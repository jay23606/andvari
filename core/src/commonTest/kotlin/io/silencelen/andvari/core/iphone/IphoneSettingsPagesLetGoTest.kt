package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A lock, a sign-out, and the server's policy removing this device's copy, each while a page of Settings' first section
 * stands inside Settings' sheet: nothing of that page, of Settings or of the sheet stands after it. After a lock and an
 * unlock, and after the policy's removal (the vault composed again for the same account with no lock between), the list
 * stands with no sheet; after a sign-out no page is held at all.
 */
class IphoneSettingsPagesLetGoTest {
    /** The fake, whose content can be handed as a new instance over the same vault, as a composition with no lock between is. */
    private class Composed(val fake: FakeAppApi) : AppApi by fake {
        private var handed: Wrapped? = null

        /** The next read of [content] hands a new content over the same vault. */
        fun recompose() {
            handed = null
        }

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Wrapped(c).also { handed = it }
            }
    }

    /** A road away from the open vault's pages, as the person or the engine takes it. */
    private class Road(val what: String, val take: (SheetBed, Composed) -> Unit)

    private val roads = listOf(
        Road("a lock") { b, _ ->
            b.lock()
            nothingHeld(b, "a lock, while locked")
            b.unlock()
        },
        Road("a sign-out") { b, _ -> b.signOutNow() },
        Road("the policy's removal of the copy") { b, c ->
            val before = b.m.content.value
            b.fake.script.policyCopyRemoved(notSent = 0)
            c.recompose()
            b.seen()
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: the account goes on")
            assertNotNull(b.api.snapshot.policyWipe, "the bed: the policy's notice")
            assertNotSame(before, b.m.content.value, "the bed: a new content over the same vault")
        },
    )

    /** No Settings, no page of its first section and no item's page is held or on show, and no sheet is drawn. */
    private fun nothingHeld(b: SheetBed, what: String) {
        assertFalse(b.m.settingsHeld, "$what: no Settings held")
        assertFalse(b.m.sharingHeld, "$what: no Sharing page held")
        assertFalse(b.m.settingsOnShow() || b.m.sharingOnShow() || b.m.healthOnShow() || b.m.importSourceOnShow(), "$what: no page on show")
        assertNull(b.m.itemOnShow.value, "$what: no item's page")
        b.noSheet(what)
    }

    /** [page] opened inside Settings' sheet by its press in Settings' first section, then [road] taken. */
    private fun letGo(page: SettingsPage, road: Road) {
        val what = "${road.what}, ${page.what}"
        var composed: Composed? = null
        val b = SheetBed(wrap = { f -> Composed(f).also { composed = it } })
        val c = assertNotNull(composed, "the bed: the engine")
        b.settings()
        b.tap(page.press)
        assertTrue(page.stands(b.m), "the bed: ${page.what} inside Settings")
        b.inSheet(SheetKeys.SETTINGS, "the bed: ${page.what}")
        road.take(b, c)
        nothingHeld(b, what)
        if (b.api.snapshot.phase == AppPhase.UNLOCKED) {
            val ids = b.ids()
            assertTrue(IphoneVaultRows.ITEMS in ids, "$what: the list stands: $ids")
            assertFalse(page.back in ids, "$what: the page is not drawn: $ids")
            assertFalse(IphoneVaultRows.SETTINGS_TITLE in ids, "$what: Settings is not drawn: $ids")
            val state = assertNotNull(b.m.content.value, "$what: the vault is open").state
            assertNull(state.trash, "$what: no Trash open")
            assertNull(state.health, "$what: no health view open")
        } else {
            assertNull(b.m.content.value, "$what: no content handed")
        }
        b.crashes.none()
    }

    /** Attack: Sharing, opened inside Settings, held over a lock, a sign-out or the policy's removal of the copy. */
    @Test
    fun nothingOfSharingInsideSettingsOutlivesALockASignOutOrTheCopysRemoval() {
        for (road in roads) letGo(SettingsPages.ALL[0], road)
    }

    /** Attack: Password health, opened inside Settings, held over a lock, a sign-out or the policy's removal of the copy. */
    @Test
    fun nothingOfPasswordHealthInsideSettingsOutlivesALockASignOutOrTheCopysRemoval() {
        for (road in roads) letGo(SettingsPages.ALL[1], road)
    }

    /** Attack: the Trash, opened inside Settings, held over a lock, a sign-out or the policy's removal of the copy. */
    @Test
    fun nothingOfTheTrashInsideSettingsOutlivesALockASignOutOrTheCopysRemoval() {
        for (road in roads) letGo(SettingsPages.ALL[2], road)
    }

    /** Attack: the import's first page, opened inside Settings, held over a lock, a sign-out or the policy's removal of the copy. */
    @Test
    fun nothingOfTheImportsFirstPageInsideSettingsOutlivesALockASignOutOrTheCopysRemoval() {
        for (road in roads) letGo(SettingsPages.ALL[3], road)
    }
}
