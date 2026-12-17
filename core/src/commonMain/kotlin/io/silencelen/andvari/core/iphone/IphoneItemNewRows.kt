package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.VaultContent

/**
 * The rows of a new item's editor, drawn in place of the vault's list (no search, no items, none of the list's bar presses): the way out, Cancel in
 * the bar as the new item's sheet has it ([IphoneForm.backWords]), which asks before leaving and closes nothing; the title with the words of the New menu's item for its kind; where the content offers more than one vault
 * for a new item, the choice of the vault, the personal one chosen until the person chooses another, and under a chosen
 * shared vault the line that everyone in it will see the item; the name, which starts empty; the kind's own fields as the
 * existing item's editor draws them ([IphoneItemEditRows.ownFields]) and the notes last, each with no start but a login's
 * password, which starts only with the password its Generate press made ([IphoneItemEditRows.generateRows]); directly
 * after the notes, as Android's editor has it, the new item's files with a Remove each and the limits ([IphoneItemEditRows.fileRows]); the engine's message of a save that was not done, where one is held; and the save press, Save in the bar
 * ([IphoneForm.barWords]). While the
 * question for leaving stands, it is the editor's last row, in place; while a save runs, neither the way back, the
 * vault's choices nor the question's answers are enabled. Every id carries the editor's number
 * ([IphoneTrustModel.AddingItem.number]), so nothing kept from one editor acts in another.
 */
internal object IphoneItemNewRows {
    /** The root of every id of the editor. */
    const val ROOT = "vault.item.new"

    /** The kinds a new item can be, as the engine's detail names them, in the order the list offers them. */
    val KINDS = listOf("login", "card", "note")

    fun rows(form: IphoneForm, content: VaultContent, adding: IphoneTrustModel.AddingItem, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val number = adding.number
        val opening = adding.opening
        val id = "$ROOT.$number"
        // While the save runs, no way out of the editor is offered and the vault stays as it is.
        val leaving = !busy && !adding.saving
        val rows = ArrayList<IphoneRow>()
        rows += form.backWords("$id.back", IphoneBarWord.CANCEL, leaving) {
            actions.askLeaveAddingItem(number)
        }
        // The title says what the New menu's item said: New login, New card or New note.
        rows += IphoneRow.Title("$id.title", IphoneSentences.placeholder(IphoneVaultRows.newWords(adding.kind)), false, false)
        rows += vaultRows(form, id, content, adding, leaving, actions)
        // A change of any input tells the editor it holds work not saved yet, with nothing of the text.
        val changed = { actions.editorChanged(number) }
        rows += form.input(
            "$id.name",
            IphoneSentences.placeholder(IphonePlaceholder.ITEM_NAME),
            IphoneInputKind.NAME,
            false,
            false,
            false,
            false,
            null,
            changed = changed,
        )
        // The kind's own fields, as the existing item's editor draws them, with nothing filled in.
        val own = IphoneItemEditRows.ownFields(adding.kind)
        for ((field, look) in own) {
            val (ending, label, kind) = look
            // A secret field is drawn hidden with the eye, of a kind the system offers no password of its own for.
            val eye = kind == IphoneInputKind.NO_LEARN
            if (field != IphoneTrustModel.EditField.PASSWORD) {
                rows += form.input("$id.$ending", IphoneSentences.placeholder(label), kind, false, eye, false, false, null, changed = changed)
                continue
            }
            // A login's password starts with the password its Generate press made, once, and with nothing otherwise.
            rows += form.input("$id.$ending", IphoneSentences.placeholder(label), kind, false, eye, false, false, null, changed = changed) {
                actions.addingPasswordStart(opening, number)
            }
            rows += IphoneItemEditRows.generateRows(form, id, "$id.$ending", adding.generateAsk != null, leaving) { typed ->
                actions.generateInAddingItem(opening, number, typed)
            }
        }
        // Every kind ends with the notes (a note's text): of many lines, not learned by the keyboard, never echoed.
        rows += form.input(
            "$id.${IphoneItemEditRows.NOTES}",
            IphoneSentences.placeholder(IphonePlaceholder.ITEM_NOTES),
            IphoneInputKind.NO_LEARN,
            false,
            false,
            false,
            false,
            null,
            lines = true,
            changed = changed,
        )
        rows += IphoneItemEditRows.fileRows(form, content.state, actions.editorFilesSaid(number), !busy && !adding.saving, number, actions)
        adding.said?.let { rows += IphoneRow.Line("$id.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        val name = "$id.name"
        val fields = own.map { (field, look) -> field to "$id.${look.first}" } + (IphoneTrustModel.EditField.NOTES to "$id.${IphoneItemEditRows.NOTES}")
        val canSave = IphoneVaultRows.canAdd(content.state)
        // Save stands in the bar as its words, at the trailing edge, as the sheet's confirmation action.
        rows += form.barWords("$id.save", IphoneBarWord.SAVE, canSave && !busy && !adding.saving, adding.saving, listOf(name), fields.map { it.second }) { typed, run ->
            // Every field's text as typed, the empty text where nothing was typed; read at the press, held nowhere.
            val given = HashMap<IphoneTrustModel.EditField, String>()
            for ((field, rowId) in fields) typed[rowId]?.let { given[field] = it }
            actions.saveAddingItem(opening, number, typed[name].orEmpty(), given) { run.done() }
        }
        if (adding.leaveAsked) rows += leaveAsk(form, id, number, leaving, actions)
        return rows
    }

    /**
     * The choice of the vault, read from the content at this build ([VaultContent.vaultsForNewItems]): nothing where it
     * offers one vault or none; else a label, one choice per vault by its name with its owner on the second line
     * ([IphoneSentences.vaultOwner]), the one the editor holds chosen (where it holds none, the personal one), and under
     * a chosen vault that is not the personal one the line that everyone in it
     * will see the item. A choice's tap holds its vault only as the model checks it at the tap.
     */
    private fun vaultRows(form: IphoneForm, id: String, content: VaultContent, adding: IphoneTrustModel.AddingItem, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val offered = content.vaultsForNewItems()
        if (offered.size < 2) return emptyList()
        val number = adding.number
        val held = adding.vaultId
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$id.into.label", IphoneSentences.placeholder(IphonePlaceholder.ITEM_VAULT), IphoneLineLook.PLAIN)
        var chosenShared = false
        for (v in offered) {
            val chosen = if (held != null) v.vaultId == held else v.personal
            if (chosen && !v.personal) chosenShared = true
            val vaultId = v.vaultId
            rows += form.choice("$id.into.$vaultId", IphoneText.Plain(v.name), IphoneSentences.vaultOwner(v.owner), chosen, enabled) { actions.chooseAddingVault(number, vaultId) }
        }
        if (chosenShared) rows += IphoneRow.Line("$id.into.sees", IphoneSentences.placeholder(IphonePlaceholder.ITEM_SHARED_VAULT_SEES), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * The question for leaving the editor, in place, with the words of the item editor's own: its yes in the danger
     * style closes the editor with nothing saved ([IphoneActions.leaveAddingItem]) and its no closes the question
     * ([IphoneActions.keepAddingItem]).
     */
    private fun leaveAsk(form: IphoneForm, id: String, number: Long, answering: Boolean, actions: IphoneActions): IphoneRow.Ask {
        val ask = "$id.leave.ask"
        val yes = form.press("$id.leave.yes", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD), null, IphonePressStyle.DANGER, answering, false, emptyList()) { _, run ->
            actions.leaveAddingItem(number)
            run.done()
        }
        val no = form.press("$id.leave.keep", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP_EDITING), null, IphonePressStyle.SECOND, answering, false, emptyList()) { _, run ->
            actions.keepAddingItem(number)
            run.done()
        }
        val body = listOf(IphoneRow.Line("$ask.line", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_BODY), IphoneLineLook.PLAIN))
        return IphoneRow.Ask(ask, IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_TITLE), body, yes, no, false)
    }
}
