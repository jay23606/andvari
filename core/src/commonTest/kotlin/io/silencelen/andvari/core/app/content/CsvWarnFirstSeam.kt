package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile

/**
 * The names the shared code's CSV warn-first tests use for product code. Names are aligned here and only here: each
 * entry says what it MEANS. A body that ends in the line comment "today mirror" (upper case, see the guard in
 * jvmTest) stands in for code that does not exist yet: replace it with a one-line call into product code and drop the
 * comment. A value marked PLACEHOLDER is set to the product's own key.
 */
internal object CsvWarnFirstSeam {
    /**
     * The words of the plain-text warning a CSV export shows before anything is saved: the value of the ONE shared copy
     * key every app draws (write the key here, never a copy of its words). It also says that the place chosen may copy
     * the file to the cloud. PLACEHOLDER: null until the key exists.
     */
    val WARNING_WORDS: String? = ExportCopy.CSV_PLAIN_WARNING

    /** The words of the tick that acknowledges that warning: the value of its own shared copy key. PLACEHOLDER: null. */
    val TICK_WORDS: String? = ExportCopy.CSV_PLAIN_TICK

    /**
     * The CSV for the place the person chose, asked of the content with [formulaTick] (the formula cells' tick, as
     * today) and [plainTick] (the plain-text warning's tick). The content makes nothing without [plainTick], whether
     * or not formula cells are listed; [formulaTick] still counts only where cells are listed.
     */
    @Suppress("UNUSED_PARAMETER")
    fun csvFile(c: VaultContent, formulaTick: Boolean, plainTick: Boolean): ExportFile? =
        c.csvFile(formulaTick, plainTick)
}
