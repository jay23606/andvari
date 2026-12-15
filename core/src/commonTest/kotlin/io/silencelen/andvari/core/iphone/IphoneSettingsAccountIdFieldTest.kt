package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ClientPolicyClamps
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' account ID as one field row: its title as the label, the ID in groups of four, and its copy at the right. */
class IphoneSettingsAccountIdFieldTest {
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

        fun open(): IphoneRowList {
            assertIs<IphoneRow.Press>(all().single { it.id == IphoneVaultRows.SETTINGS }).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
            return screens.rows
        }
    }

    /** Attack: the ID drawn as a plain line, its title twice, the copy missing, giving the grouped text, or another time. */
    @Test
    fun theAccountIdIsOneFieldWithItsCopy() {
        val b = Bed()
        val l = b.open()
        val account = assertNotNull(b.api.snapshot.account)
        val f = assertIs<IphoneRow.Field>(b.all(l).single { it.id == IphoneVaultRows.SETTINGS_ACCOUNT_ID })
        assertEquals(IphoneVaultRows.SETTINGS_ACCOUNT_ID_VALUE, f.valueId)
        assertEquals(IphonePlaceholder.ACCOUNT_ID_TITLE, assertIs<IphoneText.Ph>(f.label).placeholder)
        assertEquals(IphoneVaultRows.accountIdGroups(account.accountId), assertIs<IphoneText.Plain>(f.value).text)
        assertTrue(f.mono, "fixed-width")
        assertFalse(f.masked)
        assertNull(f.eyePress)
        assertNull(f.openPress)
        assertNull(f.spoken)
        assertFalse(f.clipDone)

        val copy = assertNotNull(f.clipPress, "a copy")
        assertEquals(IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY, copy.id)
        assertEquals(IphonePlaceholder.ITEM_COPY, assertIs<IphoneText.Ph>(copy.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, copy.style)
        assertTrue(copy.givesClip && copy.enabled)
        val clip = assertNotNull(copy.tap.clip(), "a clip")
        assertEquals(account.accountId, clip.text, "the ID as the account holds it, with no space or break")
        assertEquals(b.m.clipboardClearMs().coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L), clip.goneAfterMs)

        val ids = b.ids(l)
        val at = ids.indexOf(IphoneVaultRows.SETTINGS_ACCOUNT_ID)
        assertEquals(
            listOf(IphoneVaultRows.SETTINGS_EMAIL, IphoneVaultRows.SETTINGS_ACCOUNT_ID, IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY, IphoneVaultRows.SETTINGS_ACCOUNT_ID_LINE),
            ids.subList(at - 1, at + 3),
            "after the email: the field, its copy, then its line",
        )
        val line = assertIs<IphoneRow.Line>(b.all(l).single { it.id == IphoneVaultRows.SETTINGS_ACCOUNT_ID_LINE })
        assertEquals(IphonePlaceholder.ACCOUNT_ID_LINE, assertIs<IphoneText.Ph>(line.text).placeholder)
        assertEquals(IphoneLineLook.QUIET, line.look)
        val titled = b.all(l).filterIsInstance<IphoneRow.Title>().count { (it.text as? IphoneText.Ph)?.placeholder == IphonePlaceholder.ACCOUNT_ID_TITLE }
        assertEquals(0, titled, "the title is the field's label, never a title row as well")
        b.crashes.none()
    }

    /** Attack: a copy press kept from Settings copies after the page went. */
    @Test
    fun aKeptCopyGivesNothingOnceThePageHasGone() {
        val b = Bed()
        val kept = assertIs<IphoneRow.Press>(b.all(b.open()).single { it.id == IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY })
        b.screens.actions.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: closed")
        b.screens.rows
        assertNull(kept.tap.clip(), "the page has gone")
        b.crashes.none()
    }
}
