package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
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
 * The offer of a new password for a login that refused its password, taken inside Settings' sheet: Settings, Password
 * health from its first section, then the offer's Make a new password. A save that went through leaves the login's page
 * inside the sheet, Settings under it, with the line that the new password is saved and its Close, and no editor. A save
 * that failed leaves the login's editor inside the sheet holding the made password as work not saved yet, with its
 * Cancel and its Save in the bar. A lock, a sign-out, and the server's policy removing this device's copy, each while
 * that editor stands: nothing of the editor, of the login's page, of Settings or of the sheet stands after it, and the
 * next unlock after the lock says that the edit was closed unsaved.
 */
class IphoneSettingsPagesOfferTest {
    /**
     * The fake, handing its open content with a health view whose offer for a login that refuses its password is
     * [offer] while health is open. Its content makes [MADE] at the generator's ask, answers a save with [answer] where
     * one is set (the engine then saves nothing), and notes what it is asked and told; it can be handed as a new instance
     * over the same vault, as a composition with no lock between is.
     */
    private class Offering(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var offer: HealthOfferView? = null
        val asked = ArrayList<String>()
        val told = ArrayList<Boolean>()

        /** Where set, the save answers it, and the engine saves nothing. */
        var answer: ActionResult? = null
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

            override fun generatePassword(settings: GeneratorSettings): String {
                asked += "generate"
                return MADE
            }

            override fun editorUnsaved(unsaved: Boolean) {
                told += unsaved
                inner.editorUnsaved(unsaved)
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked += "save"
                return answer ?: inner.saveLogin(itemId, input, vaultId)
            }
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
        /** The login's name, as the bed seeds it. */
        const val NAME = "Bank"

        /** The password the generator makes, not the stored one. */
        const val MADE = "made-New-Password-pw"

        /** The failed save's own words. */
        const val REFUSED = "refused-by-the-fake"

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

    /** The bed over the fake's offering face: the iPhone's model and screens, and that face. */
    private fun bed(): Pair<SheetBed, Offering> {
        var made: Offering? = null
        val b = SheetBed(wrap = { f -> Offering(f).also { made = it } })
        return b to assertNotNull(made, "the bed: the engine")
    }

    /** Settings, Password health from its first section, the offer for the login, then the offer's Make a new password. */
    private fun offerInsideSettings(b: SheetBed, api: Offering) {
        b.settings()
        b.tap(IphoneVaultRows.SETTINGS_PAGES_HEALTH)
        assertTrue(b.m.healthOnShow(), "the bed: Password health inside Settings")
        b.inSheet(SheetKeys.SETTINGS, "the bed: Password health")
        api.offer = HealthOfferView(b.login, NAME)
        api.hand()
        b.seen()
        b.tap("${IphoneHealthRows.OFFER_BAD_NEW}.${b.login}")
        assertEquals(listOf("generate", "save"), api.asked, "made once, saved once")
    }

    /** The offer's step line drawn now, at most once; null where none is drawn. */
    private fun step(b: SheetBed): IphoneRow.Line? {
        val found = b.rows().filter { it.id == IphoneVaultRows.OFFER_STEP }
        assertTrue(found.size <= 1, "the step is drawn once at most: ${b.ids()}")
        return found.firstOrNull()?.let { assertIs<IphoneRow.Line>(it, "the step is a line") }
    }

    /**
     * The offer inside Settings' sheet with its save refused: the login's editor stands inside the sheet holding the made
     * password, marked as work not saved yet, with its Cancel and its Save in the bar, over the vault's list with every
     * shown value hidden. The editor's root.
     */
    private fun failedInsideSettings(b: SheetBed, api: Offering): String {
        api.answer = ActionResult.Failed(REFUSED)
        offerInsideSettings(b, api)
        assertEquals(SheetKeys.PASSWORD, b.content().revealSecret(b.login, SecretField.PASSWORD), "nothing saved")
        val editor = assertNotNull(b.m.itemOnShow.value?.editor, "the login's editor stands: ${b.ids()}")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the login's own editor")
        val root = SheetKeys.EDIT_ROOT + editor.number
        val base = b.inSheet(SheetKeys.SETTINGS, "the editor")
        assertTrue(b.m.settingsOnShow(), "Settings held under the editor")
        assertTrue("$root.save" in b.ids(), "the editor is the sheet's page: ${b.ids()}")

        val field = assertIs<IphoneRow.Input>(b.row("$root.password"), "the password field")
        assertEquals(MADE, assertNotNull(field.start, "the field has a start").start(), "the editor holds the made password")
        assertEquals(listOf(true), api.told, "marked as work not saved yet, told once")
        assertEquals(REFUSED, assertIs<IphoneRow.Line>(b.row("$root.said"), "the save's own words").text.shown())
        assertNull(step(b), "never the site step")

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
        assertFalse(sheetWords(b.rows(base)).any { MADE in it || SheetKeys.PASSWORD in it }, "the base shows no password")
        return root
    }

    /** [road] taken while the editor of the failed save stands inside Settings' sheet: nothing of it stands after. The bed. */
    private fun letGo(road: Road): SheetBed {
        val what = road.what
        val (b, api) = bed()
        val root = failedInsideSettings(b, api)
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
        return b
    }

    /**
     * Attack: a save that went through leaving its page in a sheet of its own over Settings, an editor standing, no line
     * that the new password is saved, no Close, or a Close that takes the page away.
     */
    @Test
    fun aSavedNewPasswordLeavesTheLoginsPageInsideSettingsSheetWithItsStepAndItsClose() {
        val (b, api) = bed()
        offerInsideSettings(b, api)
        assertEquals(MADE, b.content().revealSecret(b.login, SecretField.PASSWORD), "the login holds the made password")
        val page = assertNotNull(b.m.itemOnShow.value, "a page stands")
        assertEquals(b.login, page.itemId, "the login's page")
        assertNull(page.editor, "no editor: nothing waits for a Save")
        val base = b.inSheet(SheetKeys.SETTINGS, "the login's page")
        assertTrue(b.m.settingsOnShow(), "Settings held under the login's page")
        assertFalse(b.m.healthOnShow(), "Password health left")

        val step = assertNotNull(step(b), "the step line: ${b.ids()}")
        assertEquals(IphonePlaceholder.HEALTH_NEW_PASSWORD_SAVED, assertIs<IphoneText.Ph>(step.text, "an entry's line").placeholder, "the new password is saved: now change it on the site")
        assertEquals(IphoneVaultRows.OFFER_STEP_ANNOUNCED, step.announceKey, "a status line, said once as it appears")
        val close = b.press("${IphoneVaultRows.OFFER_STEP}.close.${b.login}")
        assertTrue(close.enabled, "its Close, enabled")
        assertEquals(emptyList(), api.told, "nothing told as work not saved")
        val under = b.ids(base)
        assertTrue(IphoneVaultRows.SEARCH in under && IphoneVaultRows.ITEMS in under, "the base is the vault's list: $under")
        assertFalse(IphoneVaultRows.OFFER_STEP in under, "the step stands on the page, not in the base: $under")

        b.tap(close.id)
        assertNull(step(b), "its Close takes the step away")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "and the page stays")
        b.inSheet(SheetKeys.SETTINGS, "the page after its step's Close")
        b.crashes.none()
    }

    /**
     * Attack: a failed save opening the editor in a sheet of its own over Settings, losing the made password, leaving it
     * unmarked as work not saved, or drawing Cancel or Save away from the bar.
     */
    @Test
    fun aFailedSaveLeavesTheLoginsEditorInsideSettingsSheetHoldingTheMadePasswordAsWorkNotSaved() {
        val (b, api) = bed()
        failedInsideSettings(b, api)
        b.crashes.none()
    }

    /**
     * Attack: the failed save's editor inside Settings' sheet, or Settings under it, held over a lock, or the next unlock
     * saying nothing of the edit the lock closed, or saving the made password after it.
     */
    @Test
    fun aLockClosesThatEditorInsideSettingsAndTheNextUnlockSaysTheEditWasNotKept() {
        val b = letGo(roads[0])
        val state = assertNotNull(b.m.content.value, "opened again").state
        assertEquals(listOf("EDIT"), state.lockCut.map { it.kind.name }, "a lock closed the editor with work not saved: said once")
        assertEquals(NAME, state.lockCut.single().name, "of that login")
        val lines = b.rows().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }
        assertTrue(state.lockCut.single().line in lines, "that line is drawn: $lines")
        assertEquals(SheetKeys.PASSWORD, b.content().revealSecret(b.login, SecretField.PASSWORD), "nothing saved")
        b.crashes.none()
    }

    /** Attack: the failed save's editor inside Settings' sheet, or Settings under it, held over a sign-out. */
    @Test
    fun nothingOfThatEditorInsideSettingsOutlivesASignOut() = letGo(roads[1]).crashes.none()

    /** Attack: the failed save's editor inside Settings' sheet, or Settings under it, held over the policy's removal of the copy. */
    @Test
    fun nothingOfThatEditorInsideSettingsOutlivesTheCopysRemoval() = letGo(roads[2]).crashes.none()
}
