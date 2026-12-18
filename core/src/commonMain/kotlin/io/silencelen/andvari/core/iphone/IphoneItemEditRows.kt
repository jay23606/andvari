package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.ContentState

/**
 * The rows of the editor that stands on an item's page, in place of all the page's own rows (no secret, no copy, no code,
 * no Delete): the way out, Cancel in the bar as the editor's sheet has it ([IphoneForm.backWords]), which asks before
 * leaving and closes nothing; the title with the item's kind as Android
 * gives it; the name, starting with the item's name read from the content at the ask only; for a login, its user name,
 * password with Android's Generate press under it ([generateRows]), first address and one-time key, and for a card, its cardholder, number, expiry month, expiry year, security
 * code and postal code, each starting with the item's value read at the ask only
 * ([IphoneTrustModel.editorStart]); for every kind the notes (a note's text), of many lines, starting the same way; and
 * directly after the notes, as Android's editor has it, the item's files with a Remove each and the limits ([fileRows]); the engine's message of a save that
 * was not done, where one is held; and the save press, which changes what was typed alone. While the question for leaving stands, it is the editor's last row, in place; while a save
 * runs, neither the way back nor the question's answers are enabled. Every id carries the editor's number
 * ([IphoneTrustModel.ItemEditor.number]), so nothing kept from one editor (a press, a start, a typed text) is read or
 * acts in another.
 */
internal object IphoneItemEditRows {
    /** The root of every id of the editor and of the page's Edit press. */
    const val ROOT = "vault.item.edit"

    /** The last part of the id of the notes input, every kind's last field. */
    internal const val NOTES = "notes"

    /** The system symbol that leads the words of Generate in both editors, under both of its labels ([IphoneRow.Press.symbol]). */
    const val SYMBOL_GENERATE = "wand.and.stars"

    fun rows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        editor: IphoneTrustModel.ItemEditor,
        d: ItemDetail,
        state: ContentState,
        canSave: Boolean,
        busy: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val number = editor.number
        val id = "$ROOT.$number"
        // While the save runs, no way out of the editor is offered.
        val leaving = !busy && !editor.saving
        val rows = ArrayList<IphoneRow>()
        rows += form.backWords("$id.back", IphoneBarWord.CANCEL, leaving) {
            actions.askLeaveItemEditor(itemId, number)
        }
        rows += IphoneRow.Title("$id.title", IphoneText.ph(IphonePlaceholder.ITEM_EDIT, d.type), false, false)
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
        ) { owner.editorName(itemId, opening, number) }
        val own = ownFields(d.type)
        for ((field, look) in own) {
            val (name, label, kind) = look
            // A secret field is drawn hidden with the eye, of a kind the system offers no password of its own for.
            val eye = kind == IphoneInputKind.NO_LEARN
            val labelText = IphoneSentences.placeholder(label)
            val kept = keptHint(owner, editor, itemId, field, labelText)
            rows += form.input("$id.$name", labelText, kind, false, eye, false, false, null, kept = kept, changed = changed) {
                owner.editorStart(itemId, opening, number, field)
            }
            rows += showRows(form, "$id.$name", kept, labelText, leaving) { answered ->
                actions.showInItemEditor(itemId, opening, number, field, answered)
            }
            if (field == IphoneTrustModel.EditField.PASSWORD) {
                rows += generateRows(form, id, "$id.$name", editor.generateAsk != null, leaving) { typed ->
                    actions.generateInItemEditor(itemId, opening, number, typed)
                }
            }
        }
        // Every kind ends with the notes (a note's text): of many lines, not learned by the keyboard, never echoed.
        val notesLabel = IphoneSentences.placeholder(IphonePlaceholder.ITEM_NOTES)
        val notesKept = keptHint(owner, editor, itemId, IphoneTrustModel.EditField.NOTES, notesLabel)
        rows += form.input(
            "$id.$NOTES",
            IphoneSentences.placeholder(IphonePlaceholder.ITEM_NOTES),
            IphoneInputKind.NO_LEARN,
            false,
            false,
            false,
            false,
            null,
            lines = true,
            kept = notesKept,
            changed = changed,
        ) { owner.editorStart(itemId, opening, number, IphoneTrustModel.EditField.NOTES) }
        rows += showRows(form, "$id.$NOTES", notesKept, notesLabel, leaving) { answered ->
            actions.showInItemEditor(itemId, opening, number, IphoneTrustModel.EditField.NOTES, answered)
        }
        rows += fileRows(form, state, actions.editorFilesSaid(number), !busy && !editor.saving, number, actions)
        editor.said?.let { rows += IphoneRow.Line("$id.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        rows += savePress(form, id, itemId, opening, number, own, canSave && !busy && !editor.saving, editor.saving, actions)
        if (editor.leaveAsked) rows += leaveAsk(form, id, itemId, number, leaving, actions)
        return rows
    }

    /**
     * A login's fields after the name, in Android's order: each field with the last part of its row's id, its label and
     * its kind.
     */
    private val LOGIN_FIELDS: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = listOf(
        IphoneTrustModel.EditField.USERNAME to Triple("username", IphonePlaceholder.ITEM_USERNAME, IphoneInputKind.USERNAME),
        IphoneTrustModel.EditField.PASSWORD to Triple("password", IphonePlaceholder.ITEM_PASSWORD, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.ADDRESS to Triple("address", IphonePlaceholder.ITEM_ADDRESS, IphoneInputKind.ADDRESS),
        IphoneTrustModel.EditField.TOTP to Triple("totp", IphonePlaceholder.ITEM_TOTP, IphoneInputKind.NO_LEARN),
    )

    /**
     * A card's fields after the name, in Android's order: each field with the last part of its row's id, its label and
     * its kind.
     */
    private val CARD_FIELDS: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = listOf(
        IphoneTrustModel.EditField.CARDHOLDER to Triple("cardholder", IphonePlaceholder.ITEM_CARDHOLDER, IphoneInputKind.NAME),
        // Android's editor also names the card's brand after this label and draws a warning line under the number; both
        // follow the typed number, which the shared code does not see, so neither is drawn here.
        IphoneTrustModel.EditField.CARD_NUMBER to Triple("cardNumber", IphonePlaceholder.ITEM_CARD_NUMBER, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.EXP_MONTH to Triple("expMonth", IphonePlaceholder.ITEM_EXP_MONTH, IphoneInputKind.NUMBER),
        IphoneTrustModel.EditField.EXP_YEAR to Triple("expYear", IphonePlaceholder.ITEM_EXP_YEAR, IphoneInputKind.NUMBER),
        IphoneTrustModel.EditField.CARD_CODE to Triple("cardCode", IphonePlaceholder.ITEM_CARD_CODE, IphoneInputKind.NO_LEARN),
        IphoneTrustModel.EditField.POSTAL_CODE to Triple("postalCode", IphonePlaceholder.ITEM_POSTAL_CODE, IphoneInputKind.PLAIN),
    )

    /**
     * The fields of an item of [type] between the name and the notes: a login's four, a card's six, none for a note. The
     * new item's editor draws the same ([IphoneItemNewRows]).
     */
    internal fun ownFields(type: String): List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>> = when (type) {
        "login" -> LOGIN_FIELDS
        "card" -> CARD_FIELDS
        else -> emptyList()
    }

    /**
     * Android's Generate press under a login's password, for the editor of the id root [id]: a quiet press that hands its
     * action the password input [field] as typed, the empty text too, and sends nothing. Its label asks to replace while
     * the editor's question stands ([asked]), with the quiet note under it. [generate] answers whether a password was made;
     * then the run ends spending the password input, so that its start is asked again and answers that password; else it
     * ends with the field untouched.
     */
    /**
     * The kept hint of [field] of [itemId], spoken while the field stays empty ("{0}, unchanged. Type a new one to
     * replace it.", [IphonePlaceholder.EDITOR_SECRET_KEPT_HINT], named by its [label]); null where the editor keeps
     * nothing of that field ([IphoneTrustModel.editorKeeps]).
     */
    private fun keptHint(
        owner: IphoneTrustModel,
        editor: IphoneTrustModel.ItemEditor,
        itemId: String,
        field: IphoneTrustModel.EditField,
        label: IphoneText,
    ): IphoneText? =
        if (owner.editorKeeps(itemId, field) && field !in editor.revealed.shown) {
            IphoneText.ph(IphonePlaceholder.EDITOR_SECRET_KEPT_HINT, label.shown())
        } else {
            null
        }

    /**
     * Under a kept secret field, a quiet "Show {0}" press (named by its [label]): the stored secret comes through the ask
     * and becomes the field's start ([IphoneActions.showInItemEditor]), the field's typed text forgotten, and from then
     * on what is typed there is saved as typed. None where the field is not kept ([kept] null).
     */
    private fun showRows(
        form: IphoneForm,
        rowId: String,
        kept: IphoneText?,
        label: IphoneText,
        enabled: Boolean,
        show: ((Boolean) -> Unit) -> Unit,
    ): List<IphoneRow> {
        if (kept == null) return emptyList()
        val words = IphoneText.ph(IphonePlaceholder.SHOW_FIELD_NAMED, label.shown())
        return listOf(
            form.press("$rowId.show", words, null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                show { ok -> if (ok) run.answered(listOf(rowId)) else run.done() }
            },
        )
    }

    internal fun generateRows(form: IphoneForm, id: String, field: String, asked: Boolean, enabled: Boolean, generate: (String) -> Boolean): List<IphoneRow> {
        val label = if (asked) IphonePlaceholder.ITEM_GENERATE_REPLACE else IphonePlaceholder.ITEM_GENERATE
        val press = form.press("$id.generate", IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, enabled, false, emptyList(), listOf(field), symbol = SYMBOL_GENERATE) { typed, run ->
            val text = typed[field]
            if (text != null && generate(text)) run.answered(listOf(field)) else run.done()
        }
        if (!asked) return listOf(press)
        return listOf(press, IphoneRow.Line("$id.generate.note", IphoneSentences.placeholder(IphonePlaceholder.ITEM_GENERATE_REPLACE_NOTE), IphoneLineLook.QUIET))
    }

    /** The root of the ids of an editor's files, of an item or of a new item, which the editor's number then follows. */
    const val EDITOR = "vault.editor"

    /** What stands between a file's name and its size, as Android's editor writes it. */
    private const val FILE_PARTS = "  ·  "

    /**
     * The most bytes a file chosen for [draft] may have, as Android reads it: the most one file may be, or what the item
     * still has room for where that is less; never below 0.
     */
    internal fun fileRoom(draft: AttachmentDraftView): Long =
        minOf(draft.limits.perFileBytes, draft.limits.perItemBytes - draft.totalBytes).coerceAtLeast(0)

    /**
     * The files of the editor [number], as Android's editor lists them, only while [state] holds the engine's draft
     * ([ContentState.attachmentDraft]); every id holds the editor's number, so that a press kept from one editor never
     * acts in the next. A quiet label; the line [said] about the files, in the error look, where one is held; then, where a
     * file stands, one row of entries ([IphoneForm.menuEntry]), each file the draft keeps and then each it adds, by its own id: its name and
     * size on one line, and its menu of one press, Remove, marked destructive, which asks no question first, as on
     * Android (the dialog of the file's menu, titled with the file, is its step), enabled only while [enabled] and the
     * engine is not busy ([IphoneActions.removeEditorFile]); the menu offers no Open; the line of the limits (what the
     * files come to, the most one file and the most one item may be); while files go up ([ContentState.upload]), the line
     * of how many went up of how many; and Add a file, which asks the phone for one file within [fileRoom], enabled as
     * Remove is and only where the content can save. A file read goes to the engine ([IphoneActions.addEditorFile]); a
     * file too large or not read is said ([IphoneActions.editorFileTooLarge], [IphoneActions.editorFileNotRead]).
     */
    internal fun fileRows(form: IphoneForm, state: ContentState, said: String?, enabled: Boolean, number: Long, actions: IphoneActions): List<IphoneRow> {
        val draft = state.attachmentDraft ?: return emptyList()
        val free = enabled && !state.busy
        val files = "$EDITOR.$number.files"
        val file = "$EDITOR.$number.file"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(files, IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENTS), IphoneLineLook.QUIET)
        said?.let { rows += IphoneRow.Line("$files.said", IphoneText.Plain(it), IphoneLineLook.ERROR) }
        // One row of the files' entries, each told apart by the file's own id: its name and size on one line, and its menu.
        val entries = ArrayList<IphoneEntry>()
        for (a in draft.kept + draft.added) {
            val attachmentId = a.id
            val remove = form.menuPress(file, attachmentId, "$file.$attachmentId.remove", IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_REMOVE), true, free, emptyList()) { _, run ->
                actions.removeEditorFile(number, attachmentId)
                run.done()
            }
            entries += form.menuEntry(file, attachmentId, IphoneText.Plain(a.name + FILE_PARTS + IphoneItemRows.sizeText(a.size)), null, menu = listOf(remove))
        }
        // No file, no row: as before the entries, nothing stands between the label and the limits.
        if (entries.isNotEmpty()) rows += form.many(file, entries)
        val limits = IphoneText.ph(
            IphonePlaceholder.ATTACHMENT_LIMITS,
            IphoneItemRows.sizeText(draft.totalBytes),
            IphoneItemRows.sizeText(draft.limits.perFileBytes),
            IphoneItemRows.sizeText(draft.limits.perItemBytes),
        )
        rows += IphoneRow.Line("$files.limits", limits, IphoneLineLook.QUIET)
        state.upload?.let { rows += IphoneRow.Line("$files.sending", IphoneText.ph(IphonePlaceholder.ATTACHMENT_UPLOADING, it.done.toString(), it.total.toString()), IphoneLineLook.PLAIN) }
        val canAdd = free && IphoneVaultRows.canAdd(state)
        rows += form.fileAskPress("$files.add", IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_ADD), null, IphonePressStyle.QUIET, canAdd, { fileRoom(draft) }) { asked, run ->
            when (asked) {
                is IphoneAsked.Read -> actions.addEditorFile(number, asked.name, asked.bytes) { run.done() }
                is IphoneAsked.TooLarge -> {
                    actions.editorFileTooLarge(number, asked.size)
                    run.done()
                }
                IphoneAsked.NotRead -> {
                    actions.editorFileNotRead(number)
                    run.done()
                }
            }
        }
        return rows
    }

    /**
     * The save press, as Android's editor offers it, drawn as its words Save at the trailing edge of the bar
     * ([IphoneForm.barWords]): it sends the name as typed and the item's [own] fields (a login's four, a card's six) and
     * for every kind the notes, as typed or empty, and its run ends with the engine's answer ([IphoneActions.saveItem], for
     * the item, the opening and the editor of this list only).
     */
    private fun savePress(
        form: IphoneForm,
        id: String,
        itemId: String,
        opening: Any,
        number: Long,
        own: List<Pair<IphoneTrustModel.EditField, Triple<String, IphonePlaceholder, IphoneInputKind>>>,
        enabled: Boolean,
        saving: Boolean,
        actions: IphoneActions,
    ): IphoneRow.Press {
        val name = "$id.name"
        val fields = own.map { (field, look) -> field to "$id.${look.first}" } + (IphoneTrustModel.EditField.NOTES to "$id.$NOTES")
        return form.barWords("$id.save", IphoneBarWord.SAVE, enabled, saving, listOf(name), fields.map { it.second }) { typed, run ->
            val given = HashMap<IphoneTrustModel.EditField, String>()
            for ((field, rowId) in fields) typed[rowId]?.let { given[field] = it }
            actions.saveItem(itemId, opening, number, typed[name].orEmpty(), given) { run.done() }
        }
    }

    /**
     * The question for leaving the editor, in place: its yes in the danger style closes the editor
     * ([IphoneActions.leaveItemEditor]) and its no, Keep editing, closes the question ([IphoneActions.keepItemEditor]).
     */
    private fun leaveAsk(form: IphoneForm, id: String, itemId: String, number: Long, answering: Boolean, actions: IphoneActions): IphoneRow.Ask {
        val ask = "$id.leave.ask"
        val yes = form.press("$id.leave.yes", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD), null, IphonePressStyle.DANGER, answering, false, emptyList()) { _, run ->
            actions.leaveItemEditor(itemId, number)
            run.done()
        }
        val no = form.press("$id.leave.keep", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP_EDITING), null, IphonePressStyle.SECOND, answering, false, emptyList()) { _, run ->
            actions.keepItemEditor(itemId, number)
            run.done()
        }
        val body = listOf(IphoneRow.Line("$ask.line", IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_BODY), IphoneLineLook.PLAIN))
        return IphoneRow.Ask(ask, IphoneSentences.placeholder(IphonePlaceholder.ITEM_DISCARD_TITLE), body, yes, no, false)
    }
}
