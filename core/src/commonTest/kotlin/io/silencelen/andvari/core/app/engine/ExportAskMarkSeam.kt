package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AskState

/**
 * THE SEAM of the export ask's core tests: the only lines of this set that whoever makes the change edits, and only to
 * name what the change adds. Each entry says what it must MEAN. Entries marked PLACEHOLDER stand in for what the code at
 * the base does not have: they answer null, which no case takes for a mark, so the cases that need them fail on an
 * assertion. The change replaces each body with the product's own read of that meaning.
 */
internal object ExportAskMarkSeam {
    /**
     * MEANING: the engine's own mark on the ask [a] that it is the ask before an export (an encrypted backup or a CSV
     * file): true for that ask only, false for every other ask.
     *
     * NOW: [AskState.Asking.forExport].
     */
    fun exportMark(a: AskState.Asking): Boolean? = a.forExport

    /**
     * MEANING: the engine's own mark on the ask [a] of whether its yes opens the 30 seconds in which nothing is asked
     * again: false for an export's ask, true for a show's.
     *
     * NOW: [AskState.Asking.opensGrace].
     */
    fun opensGrace(a: AskState.Asking): Boolean? = a.opensGrace
}
