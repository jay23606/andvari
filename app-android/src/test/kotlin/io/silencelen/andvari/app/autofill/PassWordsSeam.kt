package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.trust.AndroidSaveQueue
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import io.silencelen.andvari.core.client.autofill.isCardKind
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * THE seam: the only place these tests name product code. A fix may rename or move what an entry calls; the entry
 * keeps its meaning. Each entry says what it means and what it calls today.
 */
internal object PassWordsSeam {
    private val NON_TEXT_TYPES = setOf("checkbox", "radio", "submit", "button", "reset", "image", "file", "hidden", "color", "range")

    /** The frame domain a row's field reports: an html row sits on the page, a native view has none. */
    fun domainOf(row: PassWordsRig.FieldRow): String? = if (row.isHtml) PassWordsRig.PAGE_DOMAIN else null

    fun schemeOf(row: PassWordsRig.FieldRow): String? = if (row.isHtml) PassWordsRig.PAGE_SCHEME else null

    /** The hints the platform hands over: a native view's autofillHints, or (html) the autocomplete tokens a browser maps. */
    private fun hintsOf(row: PassWordsRig.FieldRow): List<String> =
        if (row.isHtml) {
            (row.autocomplete ?: "").trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() && it != "on" && it != "off" }
        } else row.autofillHints

    /**
     * MEANING: the classifier signal the fill walk and the save walk read for this field.
     * NOW: StructureParser.signalFrom, the mapping signalOf runs on a ViewNode's values, the html field's raw
     * autocomplete attribute included. WAS: a copy of StructureParser.signalOf's mapping (a ViewNode cannot be built in a JVM test): hints, input type
     * class and variation, html tag and type, name else id else idEntry, the id when a name exists, the view's hint as
     * the label, numeric input mode for a number class, the frame domain. An html row's input type is text class with
     * no variation (only the html type says masked). MUST BECOME: whatever signalOf reads after the fix; if the fix
     * reads a new attribute (the raw autocomplete attribute, say), carry it here.
     */
    fun signalOf(row: PassWordsRig.FieldRow): FieldSignal =
        if (row.isHtml) {
            val nonText = (row.type ?: "").lowercase() in NON_TEXT_TYPES
            val attrs = mapOf("type" to row.type, "name" to row.name, "id" to row.id, "autocomplete" to row.autocomplete)
            StructureParser.signalFrom(
                autofillHints = hintsOf(row),
                inputType = if (nonText) 0 else FieldSignal.CLASS_TEXT,
                htmlTag = "input",
                attr = { attrs[it] },
                idEntry = null,
                maxTextLength = 0,
                hint = row.placeholder ?: row.ariaLabel,
                frameDomain = domainOf(row),
            )
        } else {
            StructureParser.signalFrom(
                autofillHints = row.autofillHints,
                inputType = row.inputTypeClass or row.inputTypeVariation,
                htmlTag = null,
                attr = { null },
                idEntry = row.idEntry,
                maxTextLength = 0,
                hint = row.hint,
                frameDomain = null,
            )
        }

    /** MEANING: the field is the site's new-password box. TODAY: NewPasswordSignal.isNewPassword(hints, raw autocomplete). */
    fun isNewPassword(row: PassWordsRig.FieldRow): Boolean =
        NewPasswordSignal.isNewPassword(hintsOf(row), if (row.isHtml) row.autocomplete else null)

    /**
     * MEANING: the parsed form the fill path acts on, ids = the rows' indexes.
     * NOW: parse's loop over StructureParser.refine, the step parse and the save walk share, which drops a field
     * that is a password only by its name. WAS: ONE CardForm.refine over the form's signals, USERNAME and PASSWORD
     * kept as login fields, card kinds kept apart, NONE dropped. MUST BECOME: parse's own pure step if the fix gives
     * FieldOf a new property (a masked flag, say) or filters there; factor it out of parse and call it here.
     */
    fun formOf(rows: List<PassWordsRig.FieldRow>, appPackage: String): FormOf<Int> {
        val refined = StructureParser.refine(rows.map { signalOf(it) })
        val login = ArrayList<FieldOf<Int>>()
        val cards = ArrayList<FieldOf<Int>>()
        for ((i, row) in rows.withIndex()) {
            val kind = refined.kinds[i]
            val field = FieldOf(
                id = i,
                kind = kind,
                webDomain = domainOf(row),
                isNewPassword = isNewPassword(row),
                webScheme = schemeOf(row),
                isHtml = row.isHtml,
            )
            when {
                kind == FieldKind.USERNAME || kind == FieldKind.PASSWORD -> login.add(field)
                kind.isCardKind -> cards.add(field)
                else -> {}
            }
        }
        return FormOf(login, appPackage, cards, refined.formKind)
    }

    /** MEANING: the fields a picked login writes the stored password into. TODAY: FillPlan.fillPasswordFields(form). */
    fun fillTargets(form: FormOf<Int>): List<Int> = FillPlan.fillPasswordFields(form).map { it.id }

    /**
     * MEANING: the ids that trigger "Save to andvari?" (empty = no SaveInfo, no save offered).
     * TODAY: DatasetBuilder.saveInfoFor's choice (its PASSWORD fields, else none) through DatasetBuilder.saveTrigger;
     * SaveInfo itself cannot be built in a JVM test. MUST BECOME: saveInfoFor's own pure choice if the fix filters there.
     */
    fun saveRequired(form: FormOf<Int>): List<Int> {
        val pw = form.fields.filter { it.kind == FieldKind.PASSWORD }
        if (pw.isEmpty()) return emptyList()
        val user = form.fields.filter { it.kind == FieldKind.USERNAME }
        return DatasetBuilder.saveTrigger(pw.map { it.id }, user.map { it.id }, null, form.ccFields.map { it.id }).required
    }

    /** MEANING: what a submitted form's save captures. TODAY: SaveExtractor.extract over SaveField rows built like its walk. */
    fun extract(fields: List<Pair<PassWordsRig.FieldRow, String?>>, appPackage: String): SavedCredentials =
        SaveExtractor.extract(
            fields.map { (row, value) -> SaveField(signalOf(row), value, domainOf(row), schemeOf(row), isNewPassword(row), row.isHtml) },
            appPackage,
        )

    /**
     * MEANING: the service queues the capture for core, which replaces a stored login's password with it.
     * TODAY: AutofillSave.capture with a session that takes saves.
     */
    fun queueCapture(queue: AndroidSaveQueue, crypto: CryptoProvider, creds: SavedCredentials, verifiedBrowser: Boolean): AutofillSave.Outcome =
        AutofillSave.capture(queue, crypto, creds, verifiedBrowser, AutofillSave.SaveSession(null, AutofillSave.Outcome.REFUSED), 1_000L)
}
