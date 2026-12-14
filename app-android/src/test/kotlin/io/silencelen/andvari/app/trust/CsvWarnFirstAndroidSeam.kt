package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.VaultContent

/**
 * The names Android's CSV warn-first tests use for product code. Names are aligned here and only here: each entry says
 * what it MEANS. A body that ends in the line comment "today mirror" (upper case) is replaced by a one-line call into
 * product code and the comment dropped; a value marked PLACEHOLDER is set as its entry says.
 */
internal object CsvWarnFirstAndroidSeam {
    /**
     * The words of the plain-text warning, read from the ONE shared copy key every app draws: write the key's own
     * expression here, exactly as [WARNING_KEY_REF] spells it. PLACEHOLDER: null.
     */
    val WARNING_WORDS: String? = ExportCopy.CSV_PLAIN_WARNING

    /** The words of the warning's tick, from its own shared copy key, exactly as [TICK_KEY_REF] spells it. PLACEHOLDER. */
    val TICK_WORDS: String? = ExportCopy.CSV_PLAIN_TICK

    /** The source text of the expression that names the warning's key where the dialog draws it. PLACEHOLDER. */
    const val WARNING_KEY_REF: String = "ExportCopy.CSV_PLAIN_WARNING"

    /** The source text of the expression that names the tick's key where the dialog draws it. PLACEHOLDER. */
    const val TICK_KEY_REF: String = "ExportCopy.CSV_PLAIN_TICK"

    /** The name of the export dialog's own state for the plain-text tick, declared in the dialog. PLACEHOLDER. */
    const val PLAIN_TICK_NAME: String = "plainAck"

    /**
     * The source text of the call in the dialog's main action that is [choosePlace] in product code, the plain-text
     * tick ([PLAIN_TICK_NAME]) among its arguments. PLACEHOLDER.
     */
    const val GATE_CALL: String = "exportChoosePlace(v, ack, plainAck, passphrase, confirm)"

    /**
     * What tapping "Choose where to save" does in this state: the checks that need no file first, the plain-text tick
     * among them for a CSV ([plainTick]; a backup asks for none); the picker opens through [launch] only when they
     * pass; otherwise nothing launches, and the dialog's line is returned (or null where the action was not enabled).
     */
    @Suppress("UNUSED_PARAMETER")
    fun choosePlace(v: ExportView, formulaTick: Boolean, plainTick: Boolean, passphrase: String, confirm: String, launch: (String) -> Unit): String? =
        exportChoosePlace(v, formulaTick, plainTick, passphrase, confirm, launch)

    /**
     * Everything the export does once the picker answered [doc], for a CSV with [formulaTick] and [plainTick] as the
     * dialog holds them (a backup's passphrase is not used by these tests: both arrays are empty).
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun afterPick(c: VaultContent, kind: ExportKind, formulaTick: Boolean, plainTick: Boolean, doc: PickedDocument): ExportEnd =
        exportToPicked(c, kind, formulaTick, plainTick, CharArray(0), CharArray(0), doc)

    /** The plain-text tick as the dialog holds it once an export that started with it at [before] ended as [end]. */
    @Suppress("UNUSED_PARAMETER")
    fun tickAfter(before: Boolean, end: ExportEnd): Boolean = csvPlainTickAfter(before, end)
}
