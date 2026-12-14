package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ImportBucketView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.SpaceFor
import io.silencelen.andvari.core.app.content.SpaceVerdict
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.ImportHelp

/**
 * The import's plan and its run, while the content holds a CSV import open ([ContentState.csvImport]), as a page of its
 * own in place of the vault's other pages, in Android's order: the title; what the file was read as; the note on the
 * file where there is one; the choice of the vault (one choice per vault the import offers, the one it holds chosen) or
 * the vault's name; how many items it adds, what else was found, and the rows by what happens to them; the line of a
 * shortage of space for this import; the rows that could not be read; the progress; why it stopped; how it ended; on the
 * done step, when a row that may hold something was not imported, the line that says to check those rows ([closingLine]).
 * The groups of rows are drawn in the open: on the done step the rows that could not be read are named by their place in
 * the file in their group, as the content gives them. Then the presses: the run and Cancel while it can run ([canRun]), else Close. Everything said is the engine's view, its
 * own sentences, names and counts, or a placeholder.
 */
internal object IphoneImportRows {
    const val ROOT = "vault.import"
    const val TITLE = "$ROOT.title"
    const val SOURCE = "$ROOT.source"
    const val NOTE = "$ROOT.note"
    /** The root of the import's vault choices, before a dot and the vault's id; each choice's second line says who owns it. */
    const val VAULT = "$ROOT.vault"
    const val VAULT_NAME = "$ROOT.vaultName"
    const val COUNT = "$ROOT.count"
    const val COUNTS = "$ROOT.counts"
    const val BUCKET = "$ROOT.bucket"
    const val SPACE = "$ROOT.space"
    const val ERRORS = "$ROOT.errors"
    const val PROGRESS = "$ROOT.progress"
    const val STOP = "$ROOT.stop"
    const val DONE = "$ROOT.done"
    const val CLOSING = "$ROOT.closing"
    const val RUN = "$ROOT.run"
    const val CANCEL = "$ROOT.cancel"
    const val CLOSE = "$ROOT.close"

    /** The announce key of the closing line on the done step ([closingLine]): it has one appearance. */
    const val CLOSING_ANNOUNCED = "importClosing"

    const val SOURCE_PAGE = "$ROOT.source"
    const val SOURCE_BACK = "$SOURCE_PAGE.back"
    const val SOURCE_TITLE = "$SOURCE_PAGE.title"
    const val SOURCE_SOURCES = "$SOURCE_PAGE.sources"
    const val SOURCE_PLAIN_TEXT = "$SOURCE_PAGE.plainText"
    const val SOURCE_HELP = "$SOURCE_PAGE.help"
    const val SOURCE_SAID = "$SOURCE_PAGE.said"
    const val SOURCE_CHOOSE = "$SOURCE_PAGE.choose"

    /**
     * The import's first page, before a file is chosen, in Android's order: a way back (Android's Cancel); the title; the
     * apps a file may come from, quiet; the warning that the file holds everything in plain text, in the error look; the
     * press that opens and hides the export steps and, while [helpOpen], every source of [ImportHelp.SOURCES] with its
     * label, its steps numbered from one and its note where it has one; the answer line [said], in the error look; and
     * the press that asks the phone for the file, its room the import's own ([CsvImport.MAX_BYTES]), enabled while the
     * engine is not [busy].
     */
    fun sourceRows(form: IphoneForm, helpOpen: Boolean, said: IphoneText?, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // Leaving the page asks nothing of the engine: the way back is never held.
        rows += form.back(SOURCE_BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeImportSource() }
        rows += IphoneRow.Title(SOURCE_TITLE, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_CSV), false, false)
        rows += IphoneRow.Line(SOURCE_SOURCES, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_SOURCES), IphoneLineLook.QUIET)
        rows += IphoneRow.Line(SOURCE_PLAIN_TEXT, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_PLAIN_TEXT), IphoneLineLook.ERROR)
        val helpWords = if (helpOpen) IphonePlaceholder.IMPORT_HELP_HIDE else IphonePlaceholder.IMPORT_HELP
        rows += form.press(SOURCE_HELP, IphoneSentences.placeholder(helpWords), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            actions.toggleImportHelp()
            run.done()
        }
        if (helpOpen) {
            ImportHelp.SOURCES.forEachIndexed { n, s ->
                rows += IphoneRow.Title("$SOURCE_HELP.$n", IphoneText.Plain(s.label), true, false)
                s.steps.forEachIndexed { i, step -> rows += IphoneRow.Line("$SOURCE_HELP.$n.$i", IphoneText.Plain("${i + 1}. $step"), IphoneLineLook.PLAIN) }
                s.note?.let { rows += IphoneRow.Line("$SOURCE_HELP.$n.note", IphoneText.Plain(it), IphoneLineLook.QUIET) }
            }
        }
        said?.let { rows += IphoneRow.Line(SOURCE_SAID, it, IphoneLineLook.ERROR) }
        val room = CsvImport.MAX_BYTES.toLong()
        rows += form.fileAskPress(SOURCE_CHOOSE, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_CHOOSE_FILE), null, IphonePressStyle.SECOND, !busy, { room }) { asked, run ->
            when (asked) {
                is IphoneAsked.Read -> actions.importCsv(asked.bytes) { run.done() }
                is IphoneAsked.TooLarge -> {
                    actions.importTooLarge()
                    run.done()
                }
                IphoneAsked.NotRead -> {
                    actions.importNotRead()
                    run.done()
                }
            }
        }
        return rows
    }

    /** What stands between the names of a bucket, as Android joins them. */
    private const val NAMES = ", "

    fun rows(form: IphoneForm, state: ContentState, v: CsvImportView, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_CSV), false, false)
        rows += IphoneRow.Line(SOURCE, IphoneText.Plain(v.source), IphoneLineLook.PLAIN)
        v.note?.let { rows += IphoneRow.Line(NOTE, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        for (choice in v.vaultChoices) {
            rows += form.choice("$VAULT.${idPart(choice.vaultId)}", IphoneText.Plain(choice.name), IphoneSentences.vaultOwner(choice.owner), v.vaultId == choice.vaultId, !v.busy) {
                actions.setImportVault(choice.vaultId) {}
            }
        }
        if (v.vaultChoices.isEmpty()) rows += IphoneRow.Line(VAULT_NAME, IphoneText.Plain(v.vaultName), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line(COUNT, IphoneText.ph(IphonePlaceholder.IMPORT_COUNT, v.toImport.toString()), IphoneLineLook.PLAIN)
        v.counts.forEachIndexed { n, c -> rows += IphoneRow.Line("$COUNTS.$n", IphoneText.Plain(c), IphoneLineLook.PLAIN) }
        rows += bucketRows(BUCKET, v.buckets)
        spaceLine(state)?.let { rows += IphoneRow.Line(SPACE, it, IphoneLineLook.ERROR) }
        v.errors.forEachIndexed { n, e -> rows += IphoneRow.Line("$ERRORS.$n", IphoneText.Plain(e), IphoneLineLook.ERROR) }
        v.progress?.let { rows += IphoneRow.Line(PROGRESS, IphoneText.ph(IphonePlaceholder.IMPORT_PROGRESS, it.done.toString(), it.total.toString()), IphoneLineLook.PLAIN) }
        v.error?.let { rows += IphoneRow.Line(STOP, IphoneText.Plain(it), if (stopIsFailure(v)) IphoneLineLook.ERROR else IphoneLineLook.PLAIN) }
        v.done?.let { rows += IphoneRow.Line(DONE, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        closingLine(v)?.let { rows += IphoneRow.Line(CLOSING, IphoneText.Plain(it), IphoneLineLook.PLAIN, announceKey = CLOSING_ANNOUNCED) }
        if (canRun(v)) {
            rows += form.press(RUN, IphoneSentences.placeholder(runLabel(v)), null, IphonePressStyle.SECOND, runEnabled(state, v), false, emptyList()) { _, run ->
                actions.confirmImport { run.done() }
            }
            rows += form.press(CANCEL, IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !v.busy, false, emptyList()) { _, run ->
                actions.closeImport()
                run.done()
            }
        } else {
            rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
                actions.closeImport()
                run.done()
            }
        }
        return rows
    }

    /**
     * Buckets as Android draws them, for the import's plan and the export's warnings alike: per bucket its title with the
     * count in brackets, then its names joined, quiet, where it has names. The rows' ids are [root] and the bucket's place.
     */
    fun bucketRows(root: String, buckets: List<ImportBucketView>): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        buckets.forEachIndexed { n, b ->
            rows += IphoneRow.Line("$root.$n", IphoneText.Plain(b.title + " (" + b.count + ")"), IphoneLineLook.PLAIN)
            if (b.names.isNotEmpty()) rows += IphoneRow.Line("$root.$n.names", IphoneText.Plain(b.names.joinToString(NAMES)), IphoneLineLook.QUIET)
        }
        return rows
    }

    /**
     * The import can be run, as Android's: before its first run, and again after a stop the engine says a retry can
     * finish without duplicates; not once it is done, nor after a stop that is not retryable or an import kept on this
     * device to be sent later, where a second run could add the same items twice.
     */
    fun canRun(v: CsvImportView): Boolean = v.done == null && !v.kept && (v.error == null || v.retryable)

    /** The run's press is enabled, as Android's: the import is not busy, something can be saved, and it adds something. */
    fun runEnabled(state: ContentState, v: CsvImportView): Boolean = !v.busy && IphoneVaultRows.canAdd(state) && v.toImport > 0

    /**
     * The page's last line on the done step, as Android's: when a row of the file that may hold something was not
     * imported (the view lists it in [CsvImportView.skipped] and withholds the delete advice, [CsvImportView.advisesDelete]
     * false), the content's line that says to check those rows in the file before deleting it; null otherwise. It is a
     * status line ([CLOSING_ANNOUNCED]): a screen reader says it once when the done step shows it, so that a person who
     * hears the import end also hears that rows were left out.
     */
    fun closingLine(v: CsvImportView): String? =
        if (v.done != null && !v.advisesDelete && v.skipped.isNotEmpty()) CsvImportView.NOT_IMPORTED_CLOSING else null

    /** The stop is a failure only where the import was not kept on this device to be sent later. */
    private fun stopIsFailure(v: CsvImportView): Boolean = !v.kept

    /** Try again after a stop; the import's own word before the first run. */
    private fun runLabel(v: CsvImportView): IphonePlaceholder = if (v.error != null) IphonePlaceholder.TRY_AGAIN else IphonePlaceholder.IMPORT_CONFIRM

    /** The content's line of a shortage of space, only where its check for this import says the import does not fit. */
    private fun spaceLine(state: ContentState): IphoneText? {
        val s = state.space ?: return null
        val line = s.line ?: return null
        return if (s.forWhat == SpaceFor.CSV_IMPORT && s.verdict == SpaceVerdict.NOT_ENOUGH) IphoneSentences.line(line) else null
    }

    /**
     * A vault's id as part of a row's id: letters, digits and the dash as they are, every other character as an
     * underscore, its code in hex and an underscore, so two ids never give the same part.
     */
    internal fun idPart(id: String): String = buildString {
        for (c in id) {
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-') append(c) else append('_').append(c.code.toString(16)).append('_')
        }
    }
}
