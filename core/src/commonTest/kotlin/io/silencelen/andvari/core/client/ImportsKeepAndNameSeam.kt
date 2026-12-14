package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.app.CsvImportView

/**
 * The names the import keep-and-name tests use for product code. Names are aligned here and only here: each entry says
 * what it MEANS. A body that ends in the line comment "placeholder" or "today mirror" (upper case, see the guard in
 * jvmTest) stands in for code that does not exist yet: replace it with a one-line call into product code (a mapping of
 * the product's own values to the words below is allowed) and drop the comment. A seam entry never filters, sorts,
 * repairs or works anything out itself.
 */
internal object ImportsKeepAndNameSeam {
    /**
     * One data row of the file that is not imported as an item of its own. [line] is the 1-based physical line of the
     * row's first character (the line [CsvImport.RowError] uses; a row whose quoted cell spans lines keeps its first
     * line). [reason] is one of [REASONS].
     */
    data class Skip(val line: Int, val reason: String)

    /**
     * The reasons, as the vector file spells them: every field the import carries is blank after the pinned trim
     * (empty); archived in the export (archived); of a kind the import does not read (unknown_type); a row error such
     * as wrong_field_count or bad_quote (unreadable); vault rule 1 (already_in_vault); the in-file exact duplicate
     * (duplicate_in_file).
     */
    val REASONS = setOf("empty", "archived", "unknown_type", "unreadable", "already_in_vault", "duplicate_in_file")

    /**
     * Every data row of the file that [plan] does not import as an item of its own, by line and reason, as the
     * RESULT carries it (on [CsvImport.ImportPlan.report] or beside it). Where the result keeps row errors in their
     * own list ([CsvImport.ImportReport.errors]), the entry may join that list to the skipped list: that join is the
     * only work allowed here. PLACEHOLDER: null, the result names no row by line today (skippedEmpty is a count).
     */
    fun skipped(plan: CsvImport.ImportPlan): List<Skip>? = plan.report.skipped.map { Skip(it.line, it.reason) }

    /**
     * The skipped rows the import screen's state carries, by line and reason, as a structured list that every app
     * draws (Android, the computer and the iPhone all draw [CsvImportView]): on the plan step and on the done step.
     * The view may cap how many it draws at once; this entry reads the list the view holds, which is complete.
     */
    fun shownSkipped(view: CsvImportView): List<Skip> = view.skipped.map { Skip(it.line, it.reason) }

    /**
     * The done step advises deleting the file (a structure on the view, e.g. a flag the apps read to draw the advice,
     * never a search of its words). Today every done line advises it: [io.silencelen.andvari.core.app.ImportCopy.done],
     * the some-refused line and the listed-later lines all end by telling the person to delete the file.
     */
    fun advisesDelete(view: CsvImportView): Boolean = view.advisesDelete
}
