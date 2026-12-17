package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How a sheet ends: by its own way out (Settings' way back, an editor's leaving or Save), and from outside it (a lock, the
 * engine's own lock, a sign-out, the server's end of the session), after which the next list carries neither a sheet nor
 * a base; and a base stands exactly while a sheet does, on every page.
 */
class IphoneSheetEndsTest {
    /** One way to open a sheet, with the key it is drawn under. */
    private class Opens(val key: String, val open: (SheetBed) -> Unit)

    /** One way the vault closes while a sheet stands. */
    private class Closes(val what: String, val end: (SheetBed) -> Unit)

    private val sheets = listOf(
        Opens(SheetKeys.SETTINGS) { it.settings() },
        Opens(SheetKeys.EDIT) { it.edit(it.login) },
        Opens(SheetKeys.NEW) { it.add("login") },
    )

    private val ends = listOf(
        Closes("the lock press") { b ->
            b.actions.lock()
            b.seen()
        },
        Closes("the engine's own lock") { b ->
            b.fake.lock()
            b.seen()
        },
        Closes("a sign-out") { it.signOutNow() },
        Closes("the server's end of the session") { b ->
            b.fake.script.sessionEndedByServer()
            b.seen()
        },
    )

    /**
     * Attack: a sheet that outlives Settings' way back, an editor's leaving or its Save, or ends at Keep editing; a base
     * left on a list once its sheet ended.
     */
    @Test
    fun itsOwnWayOutEndsTheSheetAndKeepEditingKeepsIt() {
        val b = SheetBed()
        b.settings()
        b.inSheet(SheetKeys.SETTINGS, "the bed: Settings")
        b.back(IphoneVaultRows.SETTINGS_BACK)
        b.noSheet("Settings' way back")

        // The editor: Keep editing keeps it, the leaving's yes and a Save end it.
        val kept = b.edit(b.login)
        b.back("$kept.back")
        b.inSheet(SheetKeys.EDIT, "the question for leaving asked")
        assertIs<IphoneRow.Ask>(b.row("$kept.leave.ask")).no.tap.press(emptyMap())
        b.seen()
        b.inSheet(SheetKeys.EDIT, "keep editing")
        b.leave(kept)
        assertNull(b.m.itemOnShow.value?.editor, "the bed: the editor left")
        assertNotNull(b.m.itemOnShow.value, "the bed: the item's page stands")
        b.noSheet("the editor left")
        val saved = b.edit(b.login)
        b.save(saved, "Bank")
        assertNull(b.m.itemOnShow.value?.editor, "the bed: the Save closed the editor")
        b.noSheet("the editor saved")
        b.back(IphoneItemRows.BACK)

        // A new item: the leaving's yes and a Save end it.
        val left = b.add("note")
        b.leave(left)
        assertNull(b.m.addingItem, "the bed: the new item left")
        b.noSheet("the new item left")
        val added = b.add("note")
        b.save(added, "k11-new-note")
        assertNull(b.m.addingItem, "the bed: the new item saved")
        b.noSheet("the new item saved")
        b.crashes.none()
    }

    /**
     * Attack: a lock, the engine's own lock, a sign-out or the server's end of the session while a sheet stands leaves the
     * next list (the lock screen, a screen before sign-in) with a sheet or a base; the sheet comes back after the unlock.
     */
    @Test
    fun aLockASignOutOrTheServersEndLeavesNoSheetAndNoBase() {
        assertTrue(sheets.size * ends.size < 20, "the bed: a bounded walk")
        for (s in sheets) {
            for (e in ends) {
                val b = SheetBed()
                s.open(b)
                b.inSheet(s.key, "${s.key}, ${e.what}: the bed")
                e.end(b)
                assertTrue(b.api.snapshot.phase != AppPhase.UNLOCKED, "${s.key}, ${e.what}: the bed: the vault closed")
                b.noSheet("${s.key}, ${e.what}")
                if (b.api.snapshot.phase == AppPhase.LOCKED) {
                    b.unlock()
                    b.noSheet("${s.key}, ${e.what}: after the unlock")
                }
                b.crashes.none()
            }
        }
    }

    /** One step of a walk over the pages: what it opens, and the key of the sheet it is drawn in (null for none). */
    private class Step(val what: String, val key: String?, val run: (SheetBed) -> Unit)

    /** Attack: a base on a list drawn in no sheet, or a sheet's list with none, on any page of the open vault. */
    @Test
    fun aBaseStandsExactlyWhileASheetDoes() {
        val b = SheetBed()
        val steps = listOf(
            Step("the list", null) { },
            Step("Settings", SheetKeys.SETTINGS) { it.settings() },
            Step("Settings left", null) { it.back(IphoneVaultRows.SETTINGS_BACK) },
            Step("an item's page", null) { it.openItem(it.login) },
            Step("its password shown", null) { it.reveal(IphoneItemRows.PASSWORD_ROW) },
            Step("its editor", SheetKeys.EDIT) { it.edit(it.login) },
            Step("its editor left", null) { x -> x.leave(SheetKeys.EDIT_ROOT + assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the editor").number) },
            Step("the list again", null) { it.back(IphoneItemRows.BACK) },
            Step("the Trash", null) { x ->
                x.actions.openTrash {}
                x.seen()
            },
            Step("the Trash left", null) { x ->
                x.actions.closeTrash()
                x.seen()
            },
            Step("Password health", null) { x ->
                x.actions.openHealth()
                x.seen()
            },
            Step("Password health left", null) { x ->
                x.actions.closeHealth()
                x.seen()
            },
            Step("Sharing", null) { x ->
                x.actions.openSharing()
                x.seen()
            },
            Step("Sharing left", null) { x ->
                x.actions.closeSharing()
                x.seen()
            },
            Step("the import's first page", null) { x ->
                x.actions.openImportSource()
                x.seen()
            },
            Step("the import's first page left", null) { x ->
                x.actions.closeImportSource()
                x.seen()
            },
            Step("a choice of Sort and filter", null) { x ->
                val recent = "${IphoneVaultRows.SORT_FILTER}.${IphoneVaultRows.SORT_FILTER_SORT}.${IphoneVaultRows.SORT_RECENT}"
                assertIs<IphoneRow.Pick>(x.row(recent)).tap.press(emptyMap())
                x.seen()
            },
            Step("a new item", SheetKeys.NEW) { it.tap("${IphoneVaultRows.NEW}.card") },
            Step("the new item left", null) { x -> x.leave(SheetKeys.NEW_ROOT + assertNotNull(x.m.addingItem, "the bed: the new item").number) },
        )
        assertTrue(steps.size < 40, "the bed: a bounded walk")
        for (s in steps) {
            s.run(b)
            val l = b.list()
            assertEquals(s.key, sheetOf(l), "${s.what}: the sheet's key")
            assertEquals(s.key != null, sheetBaseOf(l) != null, "${s.what}: a base exactly while a sheet stands")
        }
        b.crashes.none()
    }
}
