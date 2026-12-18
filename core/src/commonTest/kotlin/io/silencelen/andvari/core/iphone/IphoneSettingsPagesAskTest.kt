package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * While the ask before a secret is shown or copied stands, no page of Settings' first section opens, from Settings'
 * press or by the model's own call, over the list or inside Settings: the ask is answered or withdrawn first. A secret on
 * a page opened inside Settings' sheet is still asked for first: Password health's copy of a login's password goes
 * through the ask, and the Trash draws no secret of a deleted login and hands none.
 */
class IphoneSettingsPagesAskTest {
    /** The engine's fake with its ask, counting each secret asked for (with its use) and each read past the ask. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val uses = ArrayList<SecretUse>()
        var reveals = 0
        private var handed: Content? = null

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            uses += use
            fake.requestSecret(itemId, field, use, onResult)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                reveals++
                return inner.revealSecret(itemId, field)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** The ask before a secret raised by the engine over the page on show, standing as the snapshot says. */
    private fun askComes(b: SheetBed) {
        b.fake.useSecret(null, SecretUse.SHOW) {}
        b.seen()
        assertIs<AskState.Asking>(b.fake.snapshot.ask, "the bed: the ask stands")
    }

    /** The ask withdrawn by the engine. */
    private fun askGoes(b: SheetBed) {
        b.fake.cancelAsk()
        b.seen()
        assertNull(b.fake.snapshot.ask as? AskState.Asking, "the bed: the ask withdrawn")
    }

    /**
     * [page] while the ask stands, over the list or, [inside], inside Settings: the section's press kept from before the
     * ask (inside Settings; the list draws none) and the model's own call open nothing, and the page under the ask stays;
     * once the ask is gone, the section's press inside Settings, or the model's own call over the list, opens the page.
     */
    private fun whileAsked(page: SettingsPage, inside: Boolean) {
        val where = if (inside) "inside Settings" else "on the list"
        val b = SheetBed()
        if (inside) b.settings() else assertFalse(page.press in b.ids(), "$where: the list draws no press of the section: ${b.ids()}")
        val kept = if (inside) b.press(page.press) else null
        askComes(b)
        kept?.tap?.press(emptyMap())
        b.seen()
        page.open(b.actions)
        b.seen()
        assertFalse(page.stands(b.m), "$where: ${page.what} refused while the ask stands")
        assertEquals(inside, b.m.settingsOnShow(), "$where: the page under the ask stays")
        assertIs<AskState.Asking>(b.fake.snapshot.ask, "$where: the ask still stands")
        askGoes(b)
        if (inside) {
            b.tap(page.press)
        } else {
            page.open(b.actions)
            b.seen()
        }
        assertTrue(page.stands(b.m), "$where: ${page.what} opens once the ask is gone")
        b.crashes.none()
    }

    /** Attack: Sharing, Password health or the import's first page opened while the ask stands, over the list or inside Settings. */
    @Test
    fun noPageOfTheSectionOpensWhileTheAskStands() {
        for (inside in listOf(false, true)) {
            for (page in SettingsPages.ALL) {
                if (page.press == IphoneVaultRows.SETTINGS_PAGES_TRASH) continue
                whileAsked(page, inside)
            }
        }
    }

    /** Attack: the Trash opened while the ask stands, from Settings' press or by the model's own call. */
    @Test
    fun theTrashDoesNotOpenWhileTheAskStands() {
        val trash = SettingsPages.ALL.single { it.press == IphoneVaultRows.SETTINGS_PAGES_TRASH }
        for (inside in listOf(false, true)) whileAsked(trash, inside)
    }

    /** Attack: Password health's copy of a login's password, inside Settings' sheet, handed over or read before the ask's yes. */
    @Test
    fun passwordHealthsCopyInsideSettingsAsksFirst() {
        var counting: Counting? = null
        val b = SheetBed(wrap = { f -> Counting(f).also { counting = it } })
        val c = assertNotNull(counting, "the bed: the counting engine")
        b.settings()
        b.tap("vault.settings.pages.health")
        assertTrue(b.m.healthOnShow(), "the bed: Password health")
        b.inSheet(SheetKeys.SETTINGS, "the bed: inside Settings")
        b.actions.checkLogin(b.login)
        b.seen()
        val copy = b.ids().single { it.startsWith(IphoneHealthRows.RUN + ".") && it.endsWith(".${b.login}.copy") }
        val p = b.press(copy)
        assertFalse(p.givesClip, "the press hands its text over later, not at the tap")
        p.tap.press(emptyMap())
        b.seen()
        val ask = assertIs<AskState.Asking>(b.fake.snapshot.ask, "asked first")
        assertEquals(SecretUse.CLIPBOARD_COPY, ask.use, "asked for a clipboard copy")
        assertEquals(listOf(SecretUse.CLIPBOARD_COPY), c.uses, "asked once")
        assertNull(b.list().takeClip(), "nothing handed before the yes")
        assertEquals(0, c.reveals, "nothing read past the ask")
        b.answerTheAsk()
        val clip = assertNotNull(b.list().takeClip(), "handed after the yes")
        assertEquals(SheetKeys.PASSWORD, clip.text, "the login's password")
        assertEquals(0, c.reveals, "never read past the ask")
        assertTrue(b.m.healthOnShow() && b.m.settingsOnShow(), "still Password health inside Settings")
        b.crashes.none()
    }

    /** Attack: the Trash opened inside Settings' sheet drawing a deleted login's secret, or a press of it handing or reading one. */
    @Test
    fun theTrashInsideSettingsDrawsNoSecretAndHandsNone() {
        var counting: Counting? = null
        val b = SheetBed(wrap = { f -> Counting(f).also { counting = it } })
        val c = assertNotNull(counting, "the bed: the counting engine")
        b.crashes.scope.launch { b.content().deleteItem(b.login) }
        b.seen()
        b.settings()
        b.tap("vault.settings.pages.trash")
        val trash = assertNotNull(b.m.content.value?.state?.trash, "the bed: the Trash")
        assertTrue(trash.any { it.itemId == b.login }, "the bed: the deleted login in the Trash")
        b.inSheet(SheetKeys.SETTINGS, "the bed: inside Settings")
        val rows = rowsWithMenus(b.list())
        assertTrue(rows.any { it.id.startsWith(IphoneVaultRows.TRASH + "." + b.login) }, "the bed: the login's entry: ${rows.map { it.id }}")
        val words = sheetWords(rows) + rows.flatMap { rowTexts(it) } + rows.map { it.toString() }
        assertTrue(words.none { it.contains(SheetKeys.PASSWORD) || it.contains(SheetKeys.TOTP) }, "no secret drawn")
        val presses = rows.filterIsInstance<IphoneRow.Press>()
        assertTrue(presses.none { it.givesClip || it.opensAddress || it.returnsFile || it.printsPage }, "no press hands anything: ${presses.map { it.id }}")
        assertNull(b.list().takeClip(), "no clip waits")
        assertEquals(emptyList(), c.uses, "no secret asked for")
        assertEquals(0, c.reveals, "no secret read")
        b.crashes.none()
    }
}
