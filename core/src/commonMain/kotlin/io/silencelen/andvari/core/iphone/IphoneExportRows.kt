package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The export, while the content holds one open ([ContentState.exporting]), as a page of its own in place of the vault's
 * other pages, in Android's order: the title by kind; the note that the sync before it did not reach the server, where
 * there is one; one choice per vault, marked where it is included; the count; the warnings; for a CSV its formula cells
 * and their tick, then the plain-text warning and its tick, for a backup the tick for attached files and the two
 * passphrase fields; why nothing was written, in the error look; what was saved; the working line while the view is busy
 * or a file is being made; the press that saves; Cancel.
 * Everything said is the engine's view, its own sentences, names and counts, or a placeholder; the page holds nothing of
 * its own, and never a byte of the file.
 */
internal object IphoneExportRows {
    const val ROOT = "vault.export"
    const val TITLE = "$ROOT.title"
    const val NOTE = "$ROOT.note"
    /** The root of the export's vault choices, before a dot and the vault's id; each choice's second line says who owns it. */
    const val VAULT = "$ROOT.vault"
    const val COUNT = "$ROOT.count"
    const val WARNING = "$ROOT.warning"
    const val FILES = "$ROOT.files"
    const val LEFT_OUT = "$FILES.leftOut"
    const val PASSPHRASE = "$ROOT.passphrase"
    const val PASSPHRASE_AGAIN = "$PASSPHRASE.again"
    const val ERROR = "$ROOT.error"
    const val DONE = "$ROOT.done"
    const val WORKING = "$ROOT.working"
    const val CANCEL = "$ROOT.cancel"
    const val CELL = "$ROOT.cell"
    const val ACK = "$ROOT.ack"
    const val PLAIN = "$ROOT.plain"
    const val PLAIN_ACK = "$PLAIN.ack"
    const val SAVE = "$ROOT.save"

    /**
     * The page of [v], the export's opening [opening] as the model numbers it. For a CSV export, the cells a spreadsheet
     * would run, each as a quiet line, and their tick with the engine's own text (the form's tick, which a new opening
     * starts without), then the plain-text warning ([ExportCopy.CSV_PLAIN_WARNING]) and its own tick
     * ([ExportCopy.CSV_PLAIN_TICK], also the form's, which a new opening starts without and which goes off again once a
     * file was handed to the phone, saved or not), then after the engine's lines the press that makes the file and hands
     * it to the phone ([IphoneActions.saveExportCsv]), with what both ticks say at the press; it is enabled while the
     * plain-text tick is on, the view is not busy and no file of this export is being made or with the phone
     * ([fileRuns]). While a file is being made ([making]) the working line stands and Cancel waits, as on Android. For a
     * backup the same press sends the two passphrase fields ([IphoneActions.saveExportBackup]) and both forget their text
     * when it ends.
     */
    fun rows(form: IphoneForm, v: ExportView, opening: Int?, making: Boolean, fileRuns: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val title = if (v.kind == ExportKind.CSV) IphonePlaceholder.EXPORT_CSV else IphonePlaceholder.EXPORT_BACKUP
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(title), false, false)
        v.offlineNote?.let { rows += IphoneRow.Line(NOTE, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        for (vault in v.vaults) {
            val label = IphoneText.Plain(vault.name + " (" + vault.itemCount + ")")
            // The personal vault is always in, as Android's checkbox says: its choice is never enabled. Its second line says
            // who owns the vault, as core hands it with the line (the same words as every other vault choice).
            val owner = IphoneSentences.vaultOwner(vault.owner)
            rows += form.choice("$VAULT.${IphoneImportRows.idPart(vault.vaultId)}", label, owner, vault.included, !vault.personal && !v.busy) {
                actions.setExportVault(vault.vaultId, !vault.included)
            }
        }
        rows += IphoneRow.Line(COUNT, countWords(v.count), IphoneLineLook.PLAIN)
        rows += IphoneImportRows.bucketRows(WARNING, v.warnings)
        val csv = v.kind == ExportKind.CSV
        if (csv && v.formulaCells.isNotEmpty()) {
            v.formulaCells.forEachIndexed { n, cell -> rows += IphoneRow.Line("$CELL.$n", IphoneText.Plain(cell), IphoneLineLook.QUIET) }
            rows += form.tickRow(ACK, IphoneText.Plain(ExportCopy.FORMULA_ACK), true)
        }
        if (csv) {
            rows += IphoneRow.Line(PLAIN, IphoneText.Plain(ExportCopy.CSV_PLAIN_WARNING), IphoneLineLook.PLAIN)
            rows += form.tickRow(PLAIN_ACK, IphoneText.Plain(ExportCopy.CSV_PLAIN_TICK), true)
        }
        if (!csv) rows += backupRows(form, v, actions)
        v.error?.let { rows += IphoneRow.Line(ERROR, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        v.done?.let { rows += IphoneRow.Line(DONE, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        if (v.busy || making) rows += IphoneRow.Line(WORKING, IphoneText.ph(IphonePlaceholder.WORKING), IphoneLineLook.PLAIN)
        if (opening != null) {
            val label = IphoneSentences.placeholder(IphonePlaceholder.EXPORT_CHOOSE_PLACE)
            val sent = if (csv) emptyList() else listOf(PASSPHRASE, PASSPHRASE_AGAIN)
            val ready = !csv || form.ticked(PLAIN_ACK)
            rows += form.press(SAVE, label, null, IphonePressStyle.MAIN, ready && !v.busy && !fileRuns, false, sent) { texts, run ->
                if (csv) {
                    actions.saveExportCsv(form.ticked(ACK), form.ticked(PLAIN_ACK), opening) { file ->
                        if (file != null) {
                            // Every file asks for the tick again: it goes off once this one is handed, saved or not.
                            run.tick(PLAIN_ACK, false)
                            run.doneWithFile(file)
                        } else {
                            run.done()
                        }
                    }
                } else {
                    // Both fields forget their text when the press ends, whatever the engine answered, as Android empties
                    // them at every press; a file made is handed with that same end.
                    actions.saveExportBackup(texts[PASSPHRASE].orEmpty(), texts[PASSPHRASE_AGAIN].orEmpty(), opening) { file -> run.end(sent, false, file) }
                }
            }
        }
        rows += form.press(CANCEL, IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !v.busy && !making, false, emptyList()) { _, run ->
            actions.closeExport()
            run.done()
        }
        return rows
    }

    /**
     * A backup's own rows, at Android's place: where Android draws it (not while the copy is stopped at a jump of the
     * server's counter), the tick for attached files with their size, as the engine holds it, enabled while the view is
     * not busy, and under it the names of the files left out; then the two hidden fields of the passphrase, which the
     * save press sends. The page keeps nothing of them.
     */
    private fun backupRows(form: IphoneForm, v: ExportView, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (actions.snapshot.account?.restoredStop?.isNotEmpty() != true) {
            val label = IphoneText.ph(IphonePlaceholder.EXPORT_FILES, IphoneItemRows.sizeText(v.attachmentBytes))
            rows += form.onOff(FILES, label, v.includeAttachments, !v.busy) { actions.setExportAttachments(!v.includeAttachments) }
            if (v.attachmentsLeftOut.isNotEmpty()) {
                val names = v.attachmentsLeftOut.joinToString(", ") { ItemText.label(it) }
                rows += IphoneRow.Line(LEFT_OUT, IphoneText.Plain(names), IphoneLineLook.QUIET)
            }
        }
        rows += form.input(PASSPHRASE, IphoneSentences.placeholder(IphonePlaceholder.EXPORT_PASSPHRASE), IphoneInputKind.PASSWORD, false, true, false, false, PASSPHRASE_AGAIN)
        rows += form.input(PASSPHRASE_AGAIN, IphoneSentences.placeholder(IphonePlaceholder.EXPORT_PASSPHRASE_AGAIN), IphoneInputKind.PASSWORD, false, true, false, false, SAVE)
        return rows
    }

    /** The export's count as Android says it: its own words for one, the number for every other count, none included. */
    private fun countWords(count: Int): IphoneText =
        if (count == 1) IphoneText.ph(IphonePlaceholder.EXPORT_COUNT_ONE) else IphoneText.ph(IphonePlaceholder.EXPORT_COUNT, count.toString())
}
