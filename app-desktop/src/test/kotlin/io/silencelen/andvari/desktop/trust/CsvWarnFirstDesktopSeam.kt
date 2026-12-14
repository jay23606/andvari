package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportView

/**
 * The names the computer's CSV warn-first tests use for product code. Names are aligned here and only here: each entry
 * says what it MEANS. A body that ends in the line comment "today mirror" (upper case) is replaced by a one-line call
 * into product code and the comment dropped; a value marked PLACEHOLDER is set as its entry says.
 */
internal object CsvWarnFirstDesktopSeam {
    /**
     * The words of the plain-text warning, read from the ONE shared copy key every app draws: write the key's own
     * expression here, exactly as [WARNING_KEY_REF] spells it. PLACEHOLDER: null.
     */
    val WARNING_WORDS: String? = ExportCopy.CSV_PLAIN_WARNING

    /** The words of the warning's tick, from its own shared copy key, exactly as [TICK_KEY_REF] spells it. PLACEHOLDER. */
    val TICK_WORDS: String? = ExportCopy.CSV_PLAIN_TICK

    /** The source text of the expression that names the warning's key where the export screen draws it. PLACEHOLDER. */
    const val WARNING_KEY_REF: String = "ExportCopy.CSV_PLAIN_WARNING"

    /** The source text of the expression that names the tick's key where the export screen draws it. PLACEHOLDER. */
    const val TICK_KEY_REF: String = "ExportCopy.CSV_PLAIN_TICK"

    /**
     * The source text of the call in the main action ("Choose where to save") that is [choosePlace] in product code:
     * it comes before the Save dialog can open. PLACEHOLDER.
     */
    const val GATE_CALL: String = "exportChoosePlace(v, plainAck)"

    /**
     * The source text of the call in the export screen that asks the content for the CSV, with both ticks as the screen
     * holds them (never a constant). PLACEHOLDER.
     */
    const val MAKE_CALL: String = "c.csvFile(ack, plainAck)"

    /**
     * What pressing "Choose where to save" does in this state: for a CSV without the plain-text tick ([plainTick]) no
     * Save dialog opens and the screen's line is returned (or null where the action was not enabled); otherwise the
     * Save dialog opens through [pick] with the suggested name. A backup asks for no tick.
     */
    @Suppress("UNUSED_PARAMETER")
    fun choosePlace(v: ExportView, formulaTick: Boolean, plainTick: Boolean, pick: (String) -> Unit): String? {
        return exportChoosePlace(v, plainTick, pick)
    }

    /** The plain-text tick as the screen holds it once an export that started with it at [before] was written as [result]. */
    @Suppress("UNUSED_PARAMETER")
    fun tickAfter(before: Boolean, result: ExportWrite): Boolean = csvPlainTickAfter(before, result)
}
