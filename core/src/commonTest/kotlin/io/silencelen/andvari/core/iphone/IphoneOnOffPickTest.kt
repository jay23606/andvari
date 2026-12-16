package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.StalenessView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** [s] with [export] as its open export and [health] as its health view, each only where set. */
private fun onOffContentState(s: ContentState, export: ExportView?, health: HealthView?): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = export ?: s.exporting, health = health ?: s.health, pendingSaves = s.pendingSaves,
    appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind,
    lockCut = s.lockCut, noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/**
 * A lone on/off choice and a choice among several: the export's attached files and the health page's snoozed logins are
 * on/offs that flip at their press, and the choices of a group keep their check mark.
 */
class IphoneOnOffPickTest {
    /**
     * The fake, its content wrapped once per content: the wrapper's state holds [export] as its export and, once the
     * health page was asked for, [health] as its health view; the two on/offs' calls are counted and change the view
     * they belong to, as the engine's would.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var export: ExportView? = null
        var health: HealthView? = null
        var healthOpen = false
        val attachmentCalls = ArrayList<Boolean>()
        val showCalls = ArrayList<Boolean>()
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = onOffContentState(inner.state, export, if (healthOpen) health else null)

            override fun setExportVault(vaultId: String, included: Boolean) = Unit

            override fun setExportAttachments(include: Boolean) {
                attachmentCalls += include
                export = export?.copy(includeAttachments = include)
            }

            override fun openHealth() {
                healthOpen = true
            }

            override fun closeHealth() {
                healthOpen = false
            }

            override fun refreshHealth() = Unit

            override fun setHealthShowSnoozed(show: Boolean) {
                showCalls += show
                health = health?.copy(showSnoozed = show)
            }
        }

        override val content: VaultContent?
            get() {
                val c = ends.content
                if (c == null) {
                    wrapped = null
                    return null
                }
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == id }, id)

        fun show(v: ExportView?) {
            api.export = v
            seen()
        }

        fun press(id: String) {
            pick(id).tap.press(emptyMap())
            seen()
        }
    }

    private companion object {
        const val FILES = IphoneExportRows.FILES
        const val VAULT = IphoneExportRows.VAULT
        const val SHOW = IphoneHealthRows.SHOW_SNOOZED
        const val HEALTH = "vault.health"

        val personal = ExportVaultView("v-one", "name-one", true, 2, true)
        val shared = ExportVaultView("v-two", "name-two", false, 5, false)

        fun backup(busy: Boolean = false) = ExportView(
            kind = ExportKind.BACKUP, vaults = listOf(personal, shared), offlineNote = null, count = 3, warnings = emptyList(),
            formulaCells = emptyList(), includeAttachments = false, attachmentBytes = 0L, attachmentsLeftOut = emptyList(),
            busy = busy, error = null, done = null,
        )

        fun health(showSnoozed: Boolean) = HealthView(
            HealthTilesView(2, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(),
            listOf(StalenessView("x", "name-x", "user-x", "state-x", false, "dates-x", true, false)),
            showSnoozed, false, null, false, null, null, null, null,
        )
    }

    /** Attack: the attached files drawn as one of several, or a press that leaves the row as it was. */
    @Test
    fun theExportsAttachedFilesAreAnOnOffThatFlipsAtItsPress() {
        val b = Bed()
        b.show(backup())
        assertTrue(b.pick(FILES).onOff, "an on/off")
        assertFalse(b.pick(FILES).chosen, "off at first")
        assertTrue(b.pick(FILES).enabled)
        assertNull(b.pick(FILES).detail)
        b.press(FILES)
        assertEquals(listOf(true), b.api.attachmentCalls)
        assertTrue(b.pick(FILES).chosen, "on at the next list")
        assertTrue(b.pick(FILES).onOff)
        b.press(FILES)
        assertEquals(listOf(true, false), b.api.attachmentCalls)
        assertFalse(b.pick(FILES).chosen, "off again")
        assertTrue(b.pick(FILES).onOff)
        b.crashes.none()
    }

    /** Attack: a busy export drawing the row as something else, or its press asking anyway. */
    @Test
    fun theAttachedFilesAreDisabledWhileTheExportIsBusyAndStayAnOnOff() {
        val b = Bed()
        b.show(backup(busy = true))
        assertFalse(b.pick(FILES).enabled, "disabled while busy")
        assertTrue(b.pick(FILES).onOff, "still an on/off")
        b.press(FILES)
        assertEquals(emptyList(), b.api.attachmentCalls)
        b.show(backup())
        assertTrue(b.pick(FILES).enabled)
        assertTrue(b.pick(FILES).onOff)
        b.crashes.none()
    }

    /** Attack: the snoozed logins' choice drawn as one of several, or a press that leaves it as it was. */
    @Test
    fun theHealthPagesShowSnoozedIsAnOnOffThatFlipsAtItsPress() {
        val b = Bed()
        b.api.health = health(false)
        b.actions.openHealth()
        b.seen()
        assertTrue(b.all().any { it.id == HEALTH + ".back" }, "the bed: the health page")
        b.press(HEALTH + ".tabs.checked")
        assertTrue(b.pick(SHOW).onOff, "an on/off")
        assertFalse(b.pick(SHOW).chosen, "off as the view says")
        b.press(SHOW)
        assertEquals(listOf(true), b.api.showCalls)
        assertTrue(b.pick(SHOW).chosen, "on at the next list")
        assertTrue(b.pick(SHOW).onOff)
        b.press(SHOW)
        assertEquals(listOf(true, false), b.api.showCalls)
        assertFalse(b.pick(SHOW).chosen, "off again")
        b.crashes.none()
    }

    /** Attack: a choice among several drawn as a switch: the export's vaults and the appearance keep their check mark. */
    @Test
    fun theChoicesOfAGroupAreNotOnOffs() {
        val b = Bed()
        b.show(backup())
        val vaults = b.all().filterIsInstance<IphoneRow.Pick>().filter { it.id.startsWith("$VAULT.") }
        assertEquals(listOf("$VAULT.v-one", "$VAULT.v-two"), vaults.map { it.id })
        assertTrue(vaults.none { it.onOff }, "the vaults are one of several")
        b.show(null)

        b.actions.openSettings()
        b.seen()
        val looks = listOf(IphoneVaultRows.SETTINGS_APPEARANCE_AUTO, IphoneVaultRows.SETTINGS_APPEARANCE_LIGHT, IphoneVaultRows.SETTINGS_APPEARANCE_DARK)
        for (id in looks) assertFalse(b.pick(id).onOff, id)
        assertEquals(1, looks.count { b.pick(it).chosen }, "one appearance chosen")
        b.crashes.none()
    }

    /** Attack: the on/off maker refusing a disabled row, or a tap other than a choice's, which a press by the id would miss. */
    @Test
    fun anOnOffIsMadeAsAChoiceAndItsPressByTheIdReachesTheAction() {
        val b = Bed()
        val form = IphoneForm(b.m, null, {}, {})
        var asked = 0
        val off = form.onOff("case.onOff", IphoneText.Plain("words"), false, false) { asked++ }
        val on = form.onOff("case.onOff", IphoneText.Plain("words"), true, true) { asked++ }
        val choice = form.choice("case.onOff", IphoneText.Plain("words"), null, true, true) { asked++ }
        assertTrue(off.onOff)
        assertTrue(on.onOff)
        assertFalse(choice.onOff)
        assertFalse(off.chosen)
        assertTrue(on.chosen)
        assertFalse(off.enabled)
        assertNull(off.detail)
        assertEquals("case.onOff", on.id)
        assertEquals(choice.tap.offer, on.tap.offer)
        assertEquals(choice.tap.id, on.tap.id)
        assertEquals(listOf("choice", "case.onOff"), on.tap.offer)
        assertEquals(0, asked, "nothing runs at a make")

        b.show(backup())
        assertEquals(listOf("choice", FILES), b.pick(FILES).tap.offer)
        assertEquals(FILES, b.pick(FILES).tap.id)
        b.all().single { it.id == FILES }.let { assertIs<IphoneRow.Pick>(it).tap.press(emptyMap()) }
        b.seen()
        assertEquals(listOf(true), b.api.attachmentCalls, "the press by the id reached the action")
        b.crashes.none()
    }
}
