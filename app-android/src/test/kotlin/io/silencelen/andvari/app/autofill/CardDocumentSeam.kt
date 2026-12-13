package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FieldSignal
import io.silencelen.andvari.core.client.autofill.isCardKind

/**
 * THE seam for the card and document-field tests: the only place they name product code. A fix may rename or move
 * what an entry calls; the entry keeps its meaning. Each entry says what it means and what it calls today.
 */
internal object CardDocumentSeam {
    /** The frame domain a field reports: an html field sits on the page, a native view has none. */
    fun domainOf(f: CardDocumentRig.Field): String? = if (f.isHtml) CardDocumentRig.PAGE_DOMAIN else null

    fun schemeOf(f: CardDocumentRig.Field): String? = if (f.isHtml) CardDocumentRig.PAGE_SCHEME else null

    /** The hints the platform hands over: a view's autofillHints, or (html) the autocomplete tokens a browser maps. */
    private fun hintsOf(f: CardDocumentRig.Field): List<String> {
        val h = f.html ?: return f.native!!.autofillHints
        return (h.autocomplete ?: "").trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() && it != "on" && it != "off" }
    }

    /**
     * MEANING: the classifier signal the fill walk and the save walk read for this field.
     * TODAY: StructureParser.signalFrom, the mapping signalOf runs on a ViewNode's values. An html field is text class
     * with no variation (a list: no class), its attributes are type, name, id, autocomplete, maxlength and inputmode,
     * and the view's hint (the one label Android reads) is the placeholder, else the aria-label, else the label text.
     * MUST BECOME: whatever signalOf reads after the fix; if the fix reads a new attribute or label source, carry it
     * here.
     */
    fun signalOf(f: CardDocumentRig.Field): FieldSignal {
        val h = f.html
        if (h == null) {
            val n = f.native!!
            return StructureParser.signalFrom(
                autofillHints = n.autofillHints,
                inputType = n.inputTypeClass or n.inputTypeVariation,
                htmlTag = null,
                attr = { null },
                idEntry = n.idEntry,
                maxTextLength = n.maxTextLength,
                hint = n.hint,
                frameDomain = null,
            )
        }
        val attrs = mapOf(
            "type" to h.type,
            "name" to h.name,
            "id" to h.id,
            "autocomplete" to h.autocomplete,
            "maxlength" to h.maxlength?.toString(),
            "inputmode" to h.inputmode,
            "label" to h.label,
        )
        return StructureParser.signalFrom(
            autofillHints = hintsOf(f),
            inputType = if (h.isList) 0 else FieldSignal.CLASS_TEXT,
            htmlTag = h.tag,
            attr = { attrs[it] },
            idEntry = null,
            maxTextLength = 0,
            hint = h.placeholder ?: h.ariaLabel ?: h.label,
            frameDomain = domainOf(f),
        )
    }

    /** The autofill type of the control: a list for an html select, else text. */
    private fun autofillTypeOf(f: CardDocumentRig.Field): Int =
        if (f.html?.isList == true) CardFill.AUTOFILL_TYPE_LIST else CardFill.AUTOFILL_TYPE_TEXT

    /**
     * MEANING: each field's kind as the FILL walk decides it, over the whole form (index-aligned).
     * TODAY: StructureParser.refine, the one form-level step StructureParser.parse runs over its candidates.
     * MUST BECOME: parse's own pure step, if the fix moves the decision out of refine (factor it out and call it).
     */
    fun fillKinds(fields: List<CardDocumentRig.Field>): List<FieldKind> = StructureParser.refine(fields.map { signalOf(it) }).kinds

    /**
     * MEANING: each field's kind as the SAVE walk decides it, over the whole form (index-aligned).
     * TODAY: StructureParser.refine, the one form-level step SaveExtractor.extract runs over its fields.
     * MUST BECOME: extract's own step, if the fix gives the save walk a decision of its own.
     */
    fun saveKinds(fields: List<CardDocumentRig.Field>): List<FieldKind> = StructureParser.refine(fields.map { signalOf(it) }).kinds

    /** MEANING: the vector spelling of a kind: the card kinds by name, every other kind "none". */
    fun cardName(kind: FieldKind): String = when (kind) {
        FieldKind.CC_NUMBER -> "cc-number"
        FieldKind.CC_EXP -> "cc-exp"
        FieldKind.CC_EXP_MONTH -> "cc-exp-month"
        FieldKind.CC_EXP_YEAR -> "cc-exp-year"
        FieldKind.CC_CSC -> "cc-csc"
        FieldKind.CC_NAME -> "cc-name"
        FieldKind.CC_TYPE -> "cc-type"
        FieldKind.CC_POSTAL -> "cc-postal"
        FieldKind.USERNAME, FieldKind.PASSWORD, FieldKind.NONE -> "none"
    }

    /**
     * MEANING: the parsed form the fill path acts on, ids = the fields' indexes, the focus on [focus].
     * TODAY: parse's loop over [fillKinds]: USERNAME and PASSWORD kept as login fields, card kinds kept apart with
     * their autofill type, list choices and declared length, NONE dropped.
     */
    fun formOf(c: CardDocumentRig.Case, focus: Int): FormOf<Int> {
        val kinds = fillKinds(c.fields)
        val login = ArrayList<FieldOf<Int>>()
        val cards = ArrayList<FieldOf<Int>>()
        for ((i, f) in c.fields.withIndex()) {
            val kind = kinds[i]
            val field = FieldOf(
                id = i,
                kind = kind,
                webDomain = domainOf(f),
                autofillType = autofillTypeOf(f),
                options = f.html?.options ?: emptyList(),
                maxLength = signalOf(f).maxLength,
                webScheme = schemeOf(f),
                isHtml = f.isHtml,
            )
            when {
                kind == FieldKind.USERNAME || kind == FieldKind.PASSWORD -> login.add(field)
                kind.isCardKind -> cards.add(field)
                else -> {}
            }
        }
        val formKind = StructureParser.refine(c.fields.map { signalOf(it) }).formKind
        return FormOf(login, CardDocumentRig.packageOf(c), cards, formKind, focusedId = focus)
    }

    /**
     * MEANING: the fields a picked card writes a value into (ids), for the frame of the field in focus.
     * TODAY: FillPlan.cardResult's plan step: CardFill.plan over FillPlan.ccFillFields(form) for form.cardFillFrame.
     */
    fun cardWrites(form: FormOf<Int>, card: CardData): List<Int> {
        val frame = form.cardFillFrame ?: return emptyList()
        return CardFill.plan(FillPlan.ccFillFields(form), card, frame.domain).mapNotNull { form.ccFields.getOrNull(it.index)?.id }
    }

    /** MEANING: the card a submitted form's save captures (null: none). TODAY: SaveExtractor.extract(...).card. */
    fun extractCard(fields: List<Pair<CardDocumentRig.Field, String?>>, appPackage: String): SavedCard? =
        SaveExtractor.extract(
            fields.map { (f, value) -> SaveField(signalOf(f), value, domainOf(f), schemeOf(f), false, f.isHtml) },
            appPackage,
        ).card

    /** MEANING: the stored card the tests fill from and compare a save with. */
    fun storedCard(card: CardDocumentRig.Card): CardData =
        CardData(cardholderName = card.name, number = card.number, expMonth = card.expMonth, expYear = card.expYear, securityCode = card.csc)
}
