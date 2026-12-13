package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The checks that need no file run before the picker opens: while the passphrases differ, the passphrase is too weak or
 * missing, or the formula cells shown are not ticked, the main action opens no picker, so the person is never asked to
 * pick (or overwrite) a file for an export that will be refused. Once they pass, it opens once, with a dated name.
 */
class PickedFileKeptPickerTest {
    private fun launches(o: PickedFileRig.Opened, ack: Boolean, passphrase: CharArray, confirm: CharArray): List<String> {
        val names = mutableListOf<String>()
        val v = assertNotNull(o.view)
        PickedFileKeptSeam.choosePlace(o.content, v, ack, passphrase.concatToString(), confirm.concatToString()) { names += it }
        return names
    }

    private fun backup() = PickedFileRig.opened(ExportKind.BACKUP)

    @Test
    fun passphrasesThatDifferOpenNoPicker() {
        assertEquals(emptyList<String>(), launches(backup(), false, PickedFileRig.strong(), PickedFileRig.other()))
    }

    @Test
    fun aPassphraseTooWeakOpensNoPicker() {
        assertEquals(emptyList<String>(), launches(backup(), false, PickedFileRig.weak(), PickedFileRig.weak()))
    }

    @Test
    fun noPassphraseOpensNoPicker() {
        assertEquals(emptyList<String>(), launches(backup(), false, PickedFileRig.empty(), PickedFileRig.empty()))
    }

    @Test
    fun formulaCellsNotTickedOpenNoPicker() {
        val o = PickedFileRig.opened(ExportKind.CSV, PickedFileRig::formulaLogin)
        assertTrue(assertNotNull(o.view).formulaCells.isNotEmpty(), "control: the screen lists a formula cell")
        assertEquals(emptyList<String>(), launches(o, false, PickedFileRig.empty(), PickedFileRig.empty()))
    }

    @Test
    fun aReadyExportOpensThePickerOnce() {
        assertEquals(1, launches(backup(), false, PickedFileRig.strong(), PickedFileRig.strong()).size, "backup, passphrases good")
        val ticked = PickedFileRig.opened(ExportKind.CSV, PickedFileRig::formulaLogin)
        assertEquals(1, launches(ticked, true, PickedFileRig.empty(), PickedFileRig.empty()).size, "CSV, formula cells ticked")
        val plain = PickedFileRig.opened(ExportKind.CSV)
        assertTrue(assertNotNull(plain.view).formulaCells.isEmpty(), "control: no formula cell to tick")
        assertEquals(1, launches(plain, false, PickedFileRig.empty(), PickedFileRig.empty()).size, "CSV, nothing to tick")
    }

    /** The picker suggests the file's dated name, so an earlier export is not offered as the place by default. */
    @Test
    fun thePickerSuggestsADatedName() {
        val day = "[0-9]{4}-[0-9]{2}-[0-9]{2}"
        val b = launches(backup(), false, PickedFileRig.strong(), PickedFileRig.strong()).single()
        assertTrue(Regex("andvari-backup-$day[.]andvari").matches(b), "backup suggests a dated name: $b")
        val c = launches(PickedFileRig.opened(ExportKind.CSV), false, PickedFileRig.empty(), PickedFileRig.empty()).single()
        assertTrue(Regex("andvari-export-$day[.]csv").matches(c), "CSV suggests a dated name: $c")
    }
}
