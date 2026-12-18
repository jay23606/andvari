package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.content.emptyLine

/**
 * The rows of an item's own page, drawn by the open vault's list in place of its search and its items
 * ([IphoneVaultRows]), in the phone's order: the way back, the name, the page's head ([IphoneRow.Header]: the tile of the
 * kind and one line of the kind, the card's summary, the vault and whether the item is view only), a login's health lines ([healthRows]), then the plain fields the engine's detail gives ([ItemDetail]), each as
 * one field row of its label over its value with its copy press where it has one ([IphoneRow.Field]), and the item's
 * earlier versions ([historyRows]). The password, the
 * card's number and code and the notes stand at Android's places where the detail says the item has them, masked until
 * the person's press shows one; a secret is read from the engine only at a press, never at a build. The one-time code
 * stands after the password where the detail says the item has one: the engine's code of the moment of each build, with
 * its seconds and its copy press, or its label alone where the engine gives none. Where Android offers Delete
 * ([canDelete]), its press is the page's last row, asking first in place, and where Android offers Edit ([canEdit]), its
 * press stands in the top bar as its words. While an editor stands on the page, its rows stand in place of all the page's own
 * ([IphoneItemEditRows]).
 */
internal object IphoneItemRows {
    const val BACK = "vault.item.back"
    const val NAME = "vault.item.name"
    const val KIND = "vault.item.kind"
    const val USERNAME = "vault.item.username"
    const val ADDRESS = "vault.item.address"
    const val CARDHOLDER = "vault.item.cardholder"
    const val EXPIRY = "vault.item.expiry"
    const val POSTAL = "vault.item.postal"
    const val PASSWORD_ROW = "vault.item.password"
    const val CARD_NUMBER = "vault.item.cardNumber"
    const val CARD_CODE = "vault.item.cardCode"
    const val NOTES = "vault.item.notes"
    const val CODE = "vault.item.code"

    /** The root of the earlier versions' ids; a version's rows add a dot, its rev and their own mark. */
    const val HISTORY = "vault.item.history"

    /** The press that opens the earlier versions, before a dot and the item's id. */
    const val HISTORY_OPEN = "$HISTORY.open"
    const val HISTORY_LABEL = "$HISTORY.label"
    const val HISTORY_EMPTY = "$HISTORY.empty"
    const val HISTORY_HIDE = "$HISTORY.hide"

    /** The line of the engine's message of an open or a restore that was not done. */
    const val HISTORY_SAID = "$HISTORY.said"

    /** The question whether to restore a version, standing at that version's Restore press. */
    const val RESTORE_ASK = "$HISTORY.restore.ask"

    /** The root of a login's health rows' ids. */
    const val HEALTH = "vault.item.health"
    const val HEALTH_STRENGTH = "$HEALTH.strength"
    const val HEALTH_REUSED = "$HEALTH.reused"
    const val HEALTH_BREACHED = "$HEALTH.breached"
    const val HEALTH_USED = "$HEALTH.used"

    /**
     * The root of the gaps that make a login's health lines a section of their own, its status: the gap before them and
     * the gap after them. It stands outside [HEALTH], whose ids name the lines only.
     */
    const val STATUS = "vault.item.status"
    const val STATUS_GAP = "$STATUS.gap"
    const val STATUS_END = "$STATUS.end"

    /** The Delete press's id, before a dot and the item's id; the root of the question's and the message's ids. */
    const val DELETE = "vault.item.delete"

    /** The question whether to delete, standing at the Delete press's place. */
    const val DELETE_ASK = "$DELETE.ask"

    /** The label of a login's passkey; its value's row adds its own mark. */
    const val PASSKEY = "vault.item.passkey"

    /** The press that removes the passkey, before a dot and the item's id; the root of its answers' and its message's ids. */
    const val PASSKEY_REMOVE = "$PASSKEY.remove"

    /** The question whether to remove the passkey, standing at the press's place. */
    const val PASSKEY_ASK = "$PASSKEY.ask"

    /** The closed press of a move or copy to another vault, before a dot and the item's id; the root of its choices' ids. */
    const val MOVE = "vault.item.move"
    const val MOVE_BACK = "$MOVE.back"
    const val MOVE_NONE = "$MOVE.none"

    /** The line of the engine's message of a move or copy that was not done. */
    const val MOVE_SAID = "$MOVE.said"

    /** The root of a target vault's rows, before a dot, the vault's id and their own mark. */
    private const val MOVE_TO = "$MOVE.to"

    /** The label of the item's files; the line of a Save that gave no file. */
    const val FILES = "vault.item.files"
    const val FILES_SAID = "$FILES.said"

    /** The root of a file's rows, before a dot, the file's id and their own mark. */
    const val FILE = "vault.item.file"
    private const val FILE_NAME = ".name"
    private const val FILE_SAVE = ".save"

    /** What stands between a file's name and its size, as Android's page writes it. */
    private const val FILE_PARTS = "  ·  "

    /** The bytes of a megabyte. */
    private const val MEGABYTE = 1024L * 1024L

    /** What the question's line adds to the question's id. */
    private const val ASK_LINE = ".line"

    /** What the question's yes and no add to [DELETE], before the item's id. */
    private const val YES = ".yes."
    private const val KEEP = ".keep."

    /** What a hidden secret shows in its place: eight bullets, whatever the secret's kind or length. */
    const val MASK = "••••••••"

    /** What stands before a hidden card number's last four digits in its place: two bullets. */
    private const val CARD_MASK = "••"

    /** What a value's row adds to its label's id. */
    private const val VALUE = ".value"

    /** What the rows of the password an earlier version held add to that version's id. */
    private const val PASSWORD_PART = ".password"

    /** What a secret's show and hide presses add to its label's id, before the item's id. */
    private const val SHOW = ".show."
    private const val HIDE = ".hide."

    /** What a copy press adds to its label's id: its mark, which the item's id then follows in the press's id. */
    private const val COPY = ".copy"

    /** What the line that says a copy was made adds to its press's mark. */
    private const val SAID = ".said"

    /** What a website's open press adds to its row's id, before a dot and the item's id. */
    private const val OPEN = ".open"

    /** What the line that says a website is not opened adds to its row's id. */
    private const val REFUSED = ".refused"

    /** What the gaps that make the one-time code a section of its own add to its label's id: before it, and after it. */
    private const val CODE_GAP = ".gap"
    private const val CODE_END = ".end"

    /** How many characters of the one-time code stand in a group, as Android's page cuts it. */
    private const val CODE_GROUP = 3

    /** What stands between the parts of the kind line. */
    private const val PARTS = " · "

    /**
     * The page of [d]; [hidden]: as the base under its editor's sheet draws it ([IphoneRowList.sheetBase]), with its
     * editor closed and every shown value hidden (no secret shown, no earlier version's password, no one-time code), and
     * without a login's health lines, which are read from its password: nothing of them is read for it.
     */
    fun rows(form: IphoneForm, content: VaultContent, d: ItemDetail, busy: Boolean, actions: IphoneActions, hidden: Boolean = false): List<IphoneRow> {
        // The page of this item as the model holds it: its secrets shown at the person's press, and its model.
        val held = actions.itemOnShow?.takeIf { it.itemId == d.itemId }
        val page = if (!hidden) held else held?.let { it.withEditor(null).remade(emptyMap(), it.copied, it.copiedUntil).withVersionShown(emptyMap()) }
        // An editor standing on the page stands in place of all its rows.
        val editor = page?.editor
        if (page != null && editor != null) return IphoneItemEditRows.rows(form, page, editor, d, content.state, canDelete(d, content.state), busy, actions)
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), !busy) { actions.closeItem() }
        rows += IphoneRow.Title(NAME, IphoneText.Plain(d.name), false, false)
        rows += IphoneRow.Header(KIND, IphoneEntryKind.of(d.type), initial(d.name), IphoneText.Plain(kindLine(content, d)))
        // Each field is one field row; a hidden one stands only while the page is the model's.
        fun addSecret(id: String, label: IphonePlaceholder, f: SecretField, mono: Boolean, hiddenValue: IphoneText? = null, hiddenSpoken: IphoneText? = null) {
            if (page != null) rows += secretRows(form, page, id, label, f, mono, busy, actions, hiddenValue, hiddenSpoken)
        }
        // A plain field's copy press reads from the content at the tap: it names only the item's id, never a value the
        // list was built with. A field without [read] has no copy press.
        val itemId = d.itemId
        fun addField(id: String, label: IphonePlaceholder, value: String, mono: Boolean, read: ((VaultContent) -> String?)? = null) {
            rows += plainRows(form, page, id, label, value, mono, busy, read)
        }
        d.username?.let { addField(USERNAME, IphonePlaceholder.ITEM_USERNAME, it, true) { c -> c.itemDetail(itemId)?.username } }
        if (d.hasPassword) addSecret(PASSWORD_ROW, IphonePlaceholder.ITEM_PASSWORD, SecretField.PASSWORD, true)
        if (d.hasTotp && page != null) rows += codeRows(form, page, busy, actions, hidden)
        d.uris.forEachIndexed { i, uri -> rows += websiteRows(form, page, "$ADDRESS.$i", i, uri, busy) }
        d.card?.let { card ->
            card.cardholder?.let { addField(CARDHOLDER, IphonePlaceholder.ITEM_CARDHOLDER, it, false) { c -> c.itemDetail(itemId)?.card?.cardholder } }
            if (card.hasNumber) {
                // While hidden: two bullets and the last four the list's summary of the item gives, never read from the
                // number itself; where the summary gives none, the mask as for every other secret.
                val lastFour = content.state.items.firstOrNull { it.itemId == itemId }?.cardLastFour?.takeIf { it.isNotEmpty() }
                if (lastFour != null) {
                    val hiddenValue = IphoneText.Plain(CARD_MASK + lastFour)
                    val hiddenSpoken = IphoneText.ph(IphonePlaceholder.ITEM_CARD_NUMBER_HIDDEN_VALUE_SPOKEN, lastFour)
                    addSecret(CARD_NUMBER, IphonePlaceholder.ITEM_CARD_NUMBER, SecretField.CARD_NUMBER, true, hiddenValue, hiddenSpoken)
                } else {
                    addSecret(CARD_NUMBER, IphonePlaceholder.ITEM_CARD_NUMBER, SecretField.CARD_NUMBER, true)
                }
            }
            // The expiry as the content reads it, with its expired mark after it; else as the detail gives it. Its copy is
            // the short form, offered only where the content gives one.
            val expiry = content.cardExpiry(d.itemId)
            if (expiry != null) {
                val read: ((VaultContent) -> String?)? = if (expiry.shortExpiry != null) { c -> c.cardExpiry(itemId)?.shortExpiry } else null
                addField(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, expiry.label, true, read)
                if (expiry.expired) rows += IphoneRow.Line("$EXPIRY.expired", IphoneSentences.placeholder(IphonePlaceholder.ITEM_EXPIRED), IphoneLineLook.ERROR)
            } else {
                card.expiry?.let { addField(EXPIRY, IphonePlaceholder.ITEM_EXPIRY, it, true) }
            }
            if (card.hasCode) addSecret(CARD_CODE, IphonePlaceholder.ITEM_CARD_CODE, SecretField.CARD_CODE, true)
            card.postalCode?.takeIf { it.isNotBlank() }?.let {
                addField(POSTAL, IphonePlaceholder.ITEM_POSTAL_CODE, it, true) { c -> c.itemDetail(itemId)?.card?.postalCode?.takeIf { p -> p.isNotBlank() } }
            }
        }
        if (d.hasNotes) addSecret(NOTES, IphonePlaceholder.ITEM_NOTES, SecretField.NOTES, false)
        // A login's passkey: the site it is for, never a part of the key; its removal only where Delete is offered.
        val passkey = d.passkey?.takeIf { d.type == "login" }
        if (passkey != null) {
            addField(PASSKEY, IphonePlaceholder.ITEM_PASSKEY, passkey.rpId, true)
            if (page != null && canDelete(d, content.state)) rows += passkeyRows(form, page, d, busy, actions)
        }
        // A login's health lines: a section of their own under its fields and the one-time code's section.
        if (d.type == "login" && !hidden) addHealthSection(rows, content, d.itemId)
        if (page != null) rows += fileRows(form, page, content, d, busy, actions)
        if (page != null) rows += historyRows(form, page, content, busy, actions)
        if (page != null && canDelete(d, content.state)) {
            if (d.type in EDIT_KINDS) rows += editPress(form, page, busy, actions)
            rows += deleteRows(form, page, d, busy, actions)
        }
        if (page != null) rows += moveRows(form, page, content, busy, actions)
        return rows
    }

    /**
     * Move or copy to another vault, as Android's page ends: while [page] holds no choices, the quiet press that opens
     * them ([IphoneActions.openMoveChoices]), only where something can be saved ([IphoneVaultRows.canAdd]) and not while
     * the Delete question stands. While it holds them: the engine's message of a try that was not done, in the error
     * look; the quiet Back ([IphoneActions.closeMoveChoices]); the line that says no vault can take the item where the
     * engine offers none; else per vault the engine offers, in its order, its name, straight under it the quiet line of
     * who owns it where the choice carries an owner ([IphoneSentences.vaultOwner]), the line that everyone in it will
     * see the item where it is not the personal vault, Copy and, where the engine allows the item to move out, Move
     * ([IphoneActions.moveOrCopyItem]). Every press of the choices carries the token of their opening and is enabled only
     * while nothing is busy and no try of theirs runs; a target's ids carry the vault's id.
     */
    private fun moveRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, content: VaultContent, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val itemId = page.itemId
        val state = content.state
        val choices = page.moveOpen
        if (choices == null) {
            if (page.deleteAsked || !IphoneVaultRows.canAdd(state)) return emptyList()
            val label = IphoneSentences.placeholder(IphonePlaceholder.MOVE_OR_COPY)
            return listOf(
                form.press("$MOVE.$itemId", label, null, IphonePressStyle.QUIET, !busy && !page.deleting, false, emptyList()) { _, run ->
                    actions.openMoveChoices(itemId)
                    run.done()
                },
            )
        }
        val idle = !busy && !state.busy && !page.moving
        val rows = ArrayList<IphoneRow>()
        page.moveSaid?.let { rows += IphoneRow.Line(MOVE_SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        rows += form.press(MOVE_BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), null, IphonePressStyle.QUIET, !page.moving, false, emptyList()) { _, run ->
            actions.closeMoveChoices(itemId, choices)
            run.done()
        }
        val targets = content.moveTargets(itemId)
        if (targets.isEmpty()) {
            rows += IphoneRow.Line(MOVE_NONE, IphoneSentences.placeholder(IphonePlaceholder.MOVE_NO_TARGETS), IphoneLineLook.PLAIN)
            return rows
        }
        val canMove = content.canMoveOut(itemId)
        for (t in targets) {
            val root = "$MOVE_TO.${t.vaultId}"
            val vaultId = t.vaultId
            rows += IphoneRow.Line("$root.name", IphoneText.Plain(t.name), IphoneLineLook.PLAIN)
            IphoneSentences.vaultOwner(t.owner)?.let { rows += IphoneRow.Line("$root.owner", it, IphoneLineLook.QUIET) }
            if (!t.personal) rows += IphoneRow.Line("$root.shared", IphoneSentences.placeholder(IphonePlaceholder.ITEM_SHARED_VAULT_SEES), IphoneLineLook.QUIET)
            rows += form.press("$root.copy", IphoneSentences.placeholder(IphonePlaceholder.COPY_TO_VAULT), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                actions.moveOrCopyItem(itemId, choices, vaultId, move = false) { run.done() }
            }
            if (canMove) {
                rows += form.press("$root.move", IphoneSentences.placeholder(IphonePlaceholder.MOVE_TO_VAULT), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                    actions.moveOrCopyItem(itemId, choices, vaultId, move = true) { run.done() }
                }
            }
        }
        return rows
    }

    /**
     * The item's files, as Android's page lists them, only where the detail lists one: a quiet label; the line of the
     * last Save that gave no file, in the error look (the engine's message, or the stopped copy's line); then per file,
     * in the detail's order, its name and size on one plain line and the quiet Save press
     * ([IphoneActions.saveItemFile]), which carries this opening of the page and is enabled only while nothing is busy
     * and no read of a file runs. The press's run ends by handing the phone the file, where one is answered.
     */
    private fun fileRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, content: VaultContent, d: ItemDetail, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        if (d.attachments.isEmpty()) return emptyList()
        val itemId = page.itemId
        val files = page.files
        val opening = files.opening
        val idle = !busy && !content.state.busy && files.asked == null && !page.owner.fileReadRuns
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(FILES, IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENTS), IphoneLineLook.QUIET)
        when {
            files.stopped -> rows += IphoneRow.Line(FILES_SAID, IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_SAVE_COPY_STOPPED), IphoneLineLook.ERROR)
            files.said != null -> rows += IphoneRow.Line(FILES_SAID, IphoneText.Plain(files.said), IphoneLineLook.ERROR)
        }
        for (a in d.attachments) {
            val attachmentId = a.id
            rows += IphoneRow.Line("$FILE.$attachmentId$FILE_NAME", IphoneText.Plain(a.name + FILE_PARTS + sizeText(a.size)), IphoneLineLook.PLAIN)
            rows += form.press("$FILE.$attachmentId$FILE_SAVE", IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_SAVE), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                actions.saveItemFile(itemId, opening, attachmentId) { file -> if (file != null) run.doneWithFile(file) else run.done() }
            }
        }
        return rows
    }

    /**
     * A size for people, as Android writes it: bytes below a kilobyte, whole kilobytes rounded up below a megabyte, else
     * megabytes with one decimal, rounded half up. The whole megabytes and the rest are taken apart first, so that a size
     * near the largest number does not wrap round when it is multiplied.
     */
    fun sizeText(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${(bytes + 1023) / 1024} KB"
        else -> {
            val tenths = bytes / MEGABYTE * 10 + (bytes % MEGABYTE * 10 + MEGABYTE / 2) / MEGABYTE
            "${tenths / 10}.${tenths % 10} MB"
        }
    }

    /** A restore of an earlier version can be made now: something can be saved and the engine is not busy, as on Android. */
    fun canRestoreNow(state: ContentState): Boolean =
        !state.serverStopped && state.sync != VaultSyncState.STOPPED && !state.busy

    /**
     * The item's earlier versions, as Android's page offers them, from the state's history ([ContentState.history]) read
     * at this build. While the history is not of this item: the quiet press that opens it ([IphoneActions.openItemHistory]).
     * While it is: a quiet label; the view's own line where it has no versions; else per version, in the state's order,
     * when it was archived, its name, its detail where it has one, the password it held where it held one
     * ([versionPasswordRows]) and, where the view allows a restore, the quiet Restore
     * press, which only asks ([IphoneActions.askRestoreVersion]); the question stands in that press's place while [page]
     * holds it for that version; last, the quiet press that hides them ([IphoneActions.closeItemHistory]). The engine's
     * message of an open or a restore that was not done follows, in the error look. Every id of a version carries its rev.
     */
    private fun historyRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, content: VaultContent, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val state = content.state
        val idle = !busy && !state.busy
        val history = state.history?.takeIf { it.itemId == itemId }
        val rows = ArrayList<IphoneRow>()
        if (history == null) {
            rows += form.press("$HISTORY_OPEN.$itemId", IphoneSentences.placeholder(IphonePlaceholder.HISTORY), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                actions.openItemHistory(itemId, opening) { run.done() }
            }
        } else {
            rows += IphoneRow.Line(HISTORY_LABEL, IphoneSentences.placeholder(IphonePlaceholder.HISTORY), IphoneLineLook.QUIET)
            history.emptyLine?.let { rows += IphoneRow.Line(HISTORY_EMPTY, IphoneText.of(it), IphoneLineLook.QUIET) }
            for (v in history.versions) {
                val root = "$HISTORY.${v.rev}"
                rows += IphoneRow.Moment("$root.at", IphoneText.Plain(""), v.archivedAtMs)
                rows += IphoneRow.Line("$root.name", IphoneText.Plain(v.name), IphoneLineLook.PLAIN)
                v.detail?.let { rows += IphoneRow.Line("$root.detail", IphoneText.Plain(it), IphoneLineLook.QUIET) }
                if (v.hasPassword) rows += versionPasswordRows(form, page, "$root$PASSWORD_PART", v.rev, !idle, actions)
                if (!history.canRestore) continue
                val ask = page.versionAsk
                if (ask != null && ask.rev == v.rev) {
                    rows += restoreAsk(form, page, ask, canRestoreNow(state) && !busy, actions)
                } else {
                    rows += form.press("$root.restore", IphoneSentences.placeholder(IphonePlaceholder.TRASH_RESTORE), null, IphonePressStyle.QUIET, idle && canRestoreNow(state), false, emptyList()) { _, run ->
                        actions.askRestoreVersion(itemId, v.rev)
                        run.done()
                    }
                }
            }
            rows += form.press(HISTORY_HIDE, IphoneSentences.placeholder(IphonePlaceholder.HISTORY_HIDE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.closeItemHistory(itemId)
                run.done()
            }
        }
        page.historySaid?.let { rows += IphoneRow.Line(HISTORY_SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        return rows
    }

    /**
     * The password an earlier version held, as Android's page offers it: one field row of id [id], under the password's
     * label, in the fixed-width face; its value the mask, or the text [page] holds for the version [rev] while it is
     * shown ([IphoneTrustModel.showVersionPassword]); its eye the press that shows it, or hides it again
     * ([IphoneTrustModel.hideVersionPassword]); and its copy press, read through the ask while [page]'s item is still on
     * show ([IphoneTrustModel.versionPasswordToCopy]) and handed over as a clip ([askedClipRows]), with the line of a copy
     * Swift wrote after the row. The presses
     * carry the item's id, so a press kept from one item's page is never offered on another's.
     */
    private fun versionPasswordRows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        id: String,
        rev: Long,
        busy: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val value = page.versionShown[rev]
        val mark = id + COPY
        val eye = if (value == null) {
            form.press("$id$SHOW$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_REVEAL), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                actions.showVersionPassword(itemId, rev)
                run.done()
            }
        } else {
            form.press("$id$HIDE$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_HIDE), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                actions.hideVersionPassword(itemId, rev)
                run.done()
            }
        }
        val (clip, said) = askedClipParts(form, "$mark.$itemId", mark + SAID, page.copied == mark, busy, { owner.clipboardClearMs() }) { given ->
            owner.versionPasswordToCopy(itemId, opening, rev, mark, given)
        }
        val label = IphoneSentences.placeholder(IphonePlaceholder.ITEM_PASSWORD)
        return listOfNotNull(form.secretField(id, label, value?.let { IphoneText.Plain(it) }, true, eye, clip, page.copied == mark), said)
    }

    /**
     * The question whether to restore the version [ask] holds, as Android asks it: the question, the day it was archived
     * in its sentence's slot ([daySlot]), its yes ([IphoneActions.restoreVersion], for that version and the opening of
     * [page] only; enabled while [answering]) and its no, as the delete question's ([IphoneActions.keepVersion]). Both
     * presses carry the version's rev.
     */
    private fun restoreAsk(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, ask: IphoneTrustModel.VersionAsk, answering: Boolean, actions: IphoneActions): IphoneRow {
        val itemId = page.itemId
        val opening = page.opening
        val rev = ask.rev
        val yes = form.press("$HISTORY.restore$YES$rev", IphoneSentences.placeholder(IphonePlaceholder.TRASH_RESTORE), null, IphonePressStyle.MAIN, answering, false, emptyList()) { _, run ->
            actions.restoreVersion(itemId, opening, rev) { run.done() }
        }
        val no = form.press("$HISTORY.restore$KEEP$rev", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            actions.keepVersion(itemId)
            run.done()
        }
        val body = listOf(IphoneRow.Line(RESTORE_ASK + ASK_LINE, IphoneText.ph(IphonePlaceholder.HISTORY_RESTORE_CONFIRM_BODY, daySlot(ask.archivedAtMs)), IphoneLineLook.PLAIN))
        return IphoneRow.Ask(RESTORE_ASK, IphoneSentences.placeholder(IphonePlaceholder.HISTORY_RESTORE_CONFIRM), body, yes, no, false)
    }

    /** Delete is offered only on an item this account may change, while something can be saved at all, as on Android. */
    fun canDelete(d: ItemDetail, state: ContentState): Boolean =
        d.editable && !state.serverStopped && state.sync != VaultSyncState.STOPPED

    /** The kinds the editor changes, as the detail names them ([ItemDetail.type]), as on Android. */
    private val EDIT_KINDS = listOf("login", "card", "note")

    /** Edit is offered where Delete is ([canDelete]), on an item of a kind the editor changes, as on Android. */
    fun canEdit(d: ItemDetail, state: ContentState): Boolean = canDelete(d, state) && d.type in EDIT_KINDS

    /**
     * The page's one Edit press, drawn as its words at the trailing edge of the top bar ([IphoneBarWord.EDIT]), offered
     * where Android's page offers Edit: its tap opens the editor on [page] ([IphoneActions.openItemEditor]) and changes
     * nothing in the item. It carries the item's id, so a press kept from one item's page is never offered on another's.
     */
    private fun editPress(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, busy: Boolean, actions: IphoneActions): IphoneRow.Press {
        val itemId = page.itemId
        return form.barWords("${IphoneItemEditRows.ROOT}.$itemId", IphoneBarWord.EDIT, !busy && !page.deleting, false, emptyList(), emptyList()) { _, run ->
            actions.openItemEditor(itemId)
            run.done()
        }
    }

    /**
     * The delete's rows, as Android's page offers it: the Delete press in the danger style, which opens the question and
     * deletes nothing ([IphoneActions.askDeleteItem]); while [page] holds the question, the question in the press's place,
     * the item's name over the line that asks, its yes in the danger style ([IphoneActions.deleteItem], for the item and
     * the opening of [page] only) and its no, Keep ([IphoneActions.keepItem]), both not enabled while the delete runs; and
     * where [page] holds the engine's message of a delete that was not done, that message directly after the press. The
     * presses carry the item's id, so a press kept from one item's page is never offered on another's.
     */
    private fun deleteRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, d: ItemDetail, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val label = IphoneSentences.placeholder(IphonePlaceholder.ITEM_DELETE)
        if (page.deleteAsked) {
            val answering = !busy && !page.deleting
            val yes = form.press("$DELETE$YES$itemId", label, null, IphonePressStyle.DANGER, answering, false, emptyList()) { _, run ->
                actions.deleteItem(itemId, opening) { run.done() }
            }
            val no = form.press("$DELETE$KEEP$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP), null, IphonePressStyle.SECOND, answering, false, emptyList()) { _, run ->
                actions.keepItem(itemId)
                run.done()
            }
            val body = listOf(IphoneRow.Line(DELETE_ASK + ASK_LINE, IphoneSentences.placeholder(IphonePlaceholder.ITEM_DELETE_CONFIRM), IphoneLineLook.PLAIN))
            return listOf(IphoneRow.Ask(DELETE_ASK, IphoneText.Plain(d.name), body, yes, no, false))
        }
        val press = form.press("$DELETE.$itemId", label, null, IphonePressStyle.DANGER, !busy && !page.deleting, false, emptyList()) { _, run ->
            actions.askDeleteItem(itemId)
            run.done()
        }
        val said = page.deleteSaid ?: return listOf(press)
        return listOf(press, IphoneRow.Line(DELETE + SAID, IphoneText.Plain(said), IphoneLineLook.ERROR))
    }

    /**
     * The passkey's removal, as Delete's rows: the press in the danger style, which opens the question and removes
     * nothing ([IphoneActions.askRemovePasskey]); while [page] holds the question, the question in the press's place, the
     * item's name over the line that asks, its yes in the danger style ([IphoneActions.removePasskey], for the login and
     * the opening of [page] only) and its no, Keep ([IphoneActions.keepPasskey]), both not enabled while the removal runs;
     * and where [page] holds the content's message of a removal that was not done, that message directly after the press.
     * The presses carry the item's id, so a press kept from one item's page is never offered on another's.
     */
    private fun passkeyRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, d: ItemDetail, busy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val label = IphoneSentences.placeholder(IphonePlaceholder.ITEM_PASSKEY_REMOVE)
        if (page.passkeyAsked) {
            val answering = !busy && !page.passkeyRemoving
            val yes = form.press("$PASSKEY_REMOVE$YES$itemId", label, null, IphonePressStyle.DANGER, answering, false, emptyList()) { _, run ->
                actions.removePasskey(itemId, opening) { run.done() }
            }
            val no = form.press("$PASSKEY_REMOVE$KEEP$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_KEEP), null, IphonePressStyle.SECOND, answering, false, emptyList()) { _, run ->
                actions.keepPasskey(itemId)
                run.done()
            }
            val body = listOf(IphoneRow.Line(PASSKEY_ASK + ASK_LINE, IphoneSentences.placeholder(IphonePlaceholder.ITEM_PASSKEY_REMOVE_CONFIRM), IphoneLineLook.PLAIN))
            return listOf(IphoneRow.Ask(PASSKEY_ASK, IphoneText.Plain(d.name), body, yes, no, false))
        }
        val press = form.press("$PASSKEY_REMOVE.$itemId", label, null, IphonePressStyle.DANGER, !busy && !page.passkeyRemoving && !page.deleting, false, emptyList()) { _, run ->
            actions.askRemovePasskey(itemId)
            run.done()
        }
        val said = page.passkeySaid ?: return listOf(press)
        return listOf(press, IphoneRow.Line(PASSKEY_REMOVE + SAID, IphoneText.Plain(said), IphoneLineLook.ERROR))
    }

    /**
     * A hidden field, as one field row of id [id] ([IphoneForm.secretField]): [label] over its value, the mask while
     * hidden and the text [page] holds while shown, in the fixed-width face where [mono]; its eye the quiet press that
     * shows or hides it ([IphoneActions.showSecret], [IphoneActions.hideSecret]); and its copy press, read through the
     * ask while [page]'s item is still on show ([IphoneTrustModel.secretToCopy]) and handed over as a clip
     * ([askedClipRows]), for the model's time ([IphoneTrustModel.clipboardClearMs]), with the line of a copy Swift wrote
     * after the row. The presses carry the item's id,
     * so a press kept from one item's page is never offered on another's. [hiddenValue] and [hiddenSpoken], where given,
     * stand in place of the mask and of its spoken word while the field is hidden ([IphoneForm.secretField]).
     */
    private fun secretRows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow,
        id: String,
        label: IphonePlaceholder,
        f: SecretField,
        mono: Boolean,
        busy: Boolean,
        actions: IphoneActions,
        hiddenValue: IphoneText? = null,
        hiddenSpoken: IphoneText? = null,
    ): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val value = page.shown[f]
        val mark = id + COPY
        val eye = if (value == null) {
            form.press("$id$SHOW$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_REVEAL), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                actions.showSecret(itemId, f)
                run.done()
            }
        } else {
            form.press("$id$HIDE$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_HIDE), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                actions.hideSecret(itemId, f)
                run.done()
            }
        }
        val (clip, said) = askedClipParts(form, "$mark.$itemId", mark + SAID, page.copied == mark, busy, { owner.clipboardClearMs() }) { given ->
            owner.secretToCopy(itemId, opening, f, mark, given)
        }
        val field = form.secretField(id, IphoneSentences.placeholder(label), value?.let { IphoneText.Plain(it) }, mono, eye, clip, page.copied == mark, hiddenValue, hiddenSpoken)
        return listOfNotNull(field, said)
    }

    /**
     * A field that is never hidden, as one field row of id [id] ([IphoneForm.field]): [label] over [value], in the
     * fixed-width face where [mono]. Where [read] is given and [page] is the model's, its copy press: [read] gives the text
     * from the content at the tap, while [page]'s item is still on show in the same opening
     * ([IphoneTrustModel.plainToCopy]), for the model's time ([IphoneTrustModel.clipboardClearMs]), with the line of a
     * copy made after the row. The press carries the item's id, so a press kept from one item's page is never offered on
     * another's.
     */
    private fun plainRows(
        form: IphoneForm,
        page: IphoneTrustModel.ItemOnShow?,
        id: String,
        label: IphonePlaceholder,
        value: String,
        mono: Boolean,
        busy: Boolean,
        read: ((VaultContent) -> String?)?,
    ): List<IphoneRow> {
        val words = IphoneSentences.placeholder(label)
        val text = IphoneText.Plain(value)
        if (page == null || read == null) return listOf(form.field(id, words, text, mono))
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val mark = id + COPY
        val (clip, said) = fieldCopy(form, page, mark, busy) { owner.plainToCopy(itemId, opening, read, mark) }
        return listOfNotNull(form.field(id, words, text, mono, clip, page.copied == mark), said)
    }

    /**
     * The [n]th website the detail gives, [uri], as one field row of id [id] ([IphoneForm.field]): Website over the address
     * as saved, whole, in the fixed-width face. Where [page] is the model's: its copy press as every plain field's
     * ([plainRows]), the site read from the content at the tap ([IphoneTrustModel.plainToCopy]), with the line of a copy
     * made after the row; and, as the iPhone's one rule for an opened address says ([IphoneSiteOpening]), for an address
     * the open press to the copy's left, whose address is read from the content at the tap while [page]'s item is still on
     * show in the same opening ([IphoneTrustModel.siteToOpen]) and handed out only while it is the address the press was
     * drawn for; for a refused site no open press and, after the row and its line of a copy, the quiet line that it is not
     * opened, as the Password health page draws it; for any other site neither. The presses carry the item's id, so a press
     * kept from one item's page is never offered on another's.
     */
    private fun websiteRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow?, id: String, n: Int, uri: String, busy: Boolean): List<IphoneRow> {
        val words = IphoneSentences.placeholder(IphonePlaceholder.ITEM_ADDRESS)
        val text = IphoneText.Plain(uri)
        if (page == null) return listOf(form.field(id, words, text, true))
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val read: (VaultContent) -> String? = { c -> c.itemDetail(itemId)?.uris?.getOrNull(n) }
        val mark = id + COPY
        val (clip, said) = fieldCopy(form, page, mark, busy) { owner.plainToCopy(itemId, opening, read, mark) }
        val site = IphoneSiteOpening.of(uri)
        val open = (site as? IphoneSiteOpen.Address)?.address?.let { drawn ->
            form.addressPress("$id$OPEN.$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_OPEN_WEBSITE), null, IphonePressStyle.QUIET, !busy) {
                owner.siteToOpen(itemId, opening, read)?.takeIf { it == drawn }
            }
        }
        val refused = if (site is IphoneSiteOpen.Refused) {
            IphoneRow.Line(id + REFUSED, IphoneSentences.placeholder(IphonePlaceholder.OPEN_SITE_REFUSED), IphoneLineLook.QUIET)
        } else {
            null
        }
        return listOfNotNull(form.field(id, words, text, true, clip, page.copied == mark, open), said, refused)
    }

    /**
     * The one-time code as a section of its own, between two gaps. Nothing is read from the content at the build: the
     * code stands only once the ask answered it at the person's press ([IphoneTrustModel.showCode]) and while [page] holds
     * it ([IphoneTrustModel.ItemOnShow.code]). Then: one code row ([IphoneForm.timedCode]) with the code in groups of
     * three, large, under its label, the seconds it has left of its period, its eye that hides it again
     * ([IphoneActions.hideCode]) and its copy press. Before that, after Hide, or once its period is over: one field row as
     * a password's ([IphoneForm.secretField]), its label over the password's hidden face ([MASK]), its eye that shows it
     * ([IphoneActions.showCode]) and its copy press. The copy is read through the ask while [page]'s item is still on show
     * in the same opening ([IphoneTrustModel.codeToCopy]) and handed over as a clip ([askedClipParts]), for the model's
     * time ([IphoneTrustModel.clipboardClearMs]), with the line of a copy Swift wrote after the row. The model's tick
     * builds the page again each second while the code is shown ([IphoneTrustModel.codeBeat]). The presses carry the
     * item's id. [hidden]: as a sheet's base draws it ([IphoneRowList.sheetBase]), the code is never shown, whatever
     * [page] holds: the field row with the hidden face stands.
     */
    private fun codeRows(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, busy: Boolean, actions: IphoneActions, hidden: Boolean = false): List<IphoneRow> {
        val itemId = page.itemId
        val opening = page.opening
        val owner = page.owner
        val label = IphoneSentences.placeholder(IphonePlaceholder.ITEM_CODE)
        val gap = IphoneRow.Gap(CODE + CODE_GAP)
        val end = IphoneRow.Gap(CODE + CODE_END)
        val at = owner.clipNow()
        val shown = if (hidden) null else page.code?.takeIf { !it.over(at) }
        val mark = CODE + COPY
        val (clip, said) = askedClipParts(form, "$mark.$itemId", mark + SAID, page.copied == mark, busy, { owner.clipboardClearMs() }) { given ->
            owner.codeToCopy(itemId, opening, mark, given)
        }
        if (shown == null) {
            val show = form.press("$CODE$SHOW$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_REVEAL), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
                actions.showCode(itemId)
                run.done()
            }
            val field = form.secretField(CODE, label, null, true, show, clip, page.copied == mark)
            return listOfNotNull(gap, field, said, end)
        }
        val hide = form.press("$CODE$HIDE$itemId", IphoneSentences.placeholder(IphonePlaceholder.ITEM_HIDE), null, IphonePressStyle.QUIET, !busy, false, emptyList()) { _, run ->
            actions.hideCode(itemId)
            run.done()
        }
        val periodSeconds = (shown.periodMs / 1_000L).toInt()
        val code = form.timedCode(CODE + VALUE, label, shown.text.chunked(CODE_GROUP), shown.secondsLeft(at).toInt(), periodSeconds, clip, page.copied == mark, hide)
        return listOfNotNull(gap, code, said, end)
    }

    /**
     * A plain field's copy press of mark [mark] on [page], for the model's time ([IphoneTrustModel.clipboardClearMs]),
     * [give] read at the tap only, and, while the page holds that mark (a copy made there, its time not yet over), the
     * line that follows the field ([clipParts]): the press for the field row to hold, the line to stand after it. The
     * press's id is the mark and the item's id.
     */
    private fun fieldCopy(form: IphoneForm, page: IphoneTrustModel.ItemOnShow, mark: String, busy: Boolean, give: () -> String?): Pair<IphoneRow.Press, IphoneRow.Line?> {
        val owner = page.owner
        return clipParts(form, "$mark.${page.itemId}", mark + SAID, page.copied == mark, busy, { owner.clipboardClearMs() }, give)
    }

    /**
     * The quiet press of a copy under [id] that gives its text at the tap (a plain field or Settings' account ID field,
     * never a stored secret), for the time [clearMs] gives, [give] read at the tap only; and, while [signed] (a copy of
     * this press made, its time not yet over), the press reads that it copied and one quiet line stands under [said]: what
     * the system does with the copy, counted over the clip's own time in whole seconds ([IphoneForm.clipTime]). Null for
     * no line. A field row holds the press and draws its check while [signed], and the line stands directly after that
     * row.
     */
    internal fun clipParts(form: IphoneForm, id: String, said: String, signed: Boolean, busy: Boolean, clearMs: () -> Long, give: () -> String?): Pair<IphoneRow.Press, IphoneRow.Line?> {
        val label = IphoneSentences.placeholder(if (signed) IphonePlaceholder.ITEM_COPIED else IphonePlaceholder.ITEM_COPY)
        val press = form.clipPress(id, label, null, IphonePressStyle.QUIET, !busy, clearMs, give)
        return press to copiedLine(said, signed, clearMs)
    }

    /**
     * The copy of a STORED secret, as [clipParts] draws a copy: the same press, words and line, but the text is never
     * given at the tap. The press starts a run ([IphoneForm.clipRunPress]) whose [ask] reads the secret through the ask
     * and hands it a clip or null; the run ends with that clip ([IphoneRun.doneWithClip]), which waits in the form for
     * Swift to take once ([IphoneRowList.takeClip]), or with nothing. The press is drawn busy while the ask waits. The
     * item's page and the check run of the Password health page copy a stored secret by this one road.
     */
    internal fun askedClipRows(form: IphoneForm, id: String, said: String, signed: Boolean, busy: Boolean, clearMs: () -> Long, ask: ((IphoneClip?) -> Unit) -> Unit): List<IphoneRow> {
        val (press, line) = askedClipParts(form, id, said, signed, busy, clearMs, ask)
        return listOfNotNull(press, line)
    }

    /** The press of [askedClipRows] and, while [signed], its line; null for no line. */
    private fun askedClipParts(
        form: IphoneForm,
        id: String,
        said: String,
        signed: Boolean,
        busy: Boolean,
        clearMs: () -> Long,
        ask: ((IphoneClip?) -> Unit) -> Unit,
    ): Pair<IphoneRow.Press, IphoneRow.Line?> {
        val label = IphoneSentences.placeholder(if (signed) IphonePlaceholder.ITEM_COPIED else IphonePlaceholder.ITEM_COPY)
        val press = form.clipRunPress(id, label, null, IphonePressStyle.QUIET, !busy) { _, run ->
            ask { clip -> if (clip != null) run.doneWithClip(clip) else run.done() }
        }
        return press to copiedLine(said, signed, clearMs)
    }

    /** While [signed], the quiet line under [said] of what the system does with the copy, in whole seconds; else null. */
    private fun copiedLine(said: String, signed: Boolean, clearMs: () -> Long): IphoneRow.Line? {
        if (!signed) return null
        val seconds = IphoneForm.clipTime(clearMs()) / 1_000L
        val note = counted(seconds, IphonePlaceholder.ITEM_COPIED_NOTE, IphonePlaceholder.ITEM_COPIED_NOTE_ONE)
        return IphoneRow.Line(said, note, IphoneLineLook.QUIET)
    }

    /**
     * A login's health lines ([healthRows]) added to [rows] as a section of their own, between two gaps as the one-time
     * code's section stands. The gap before them is left out where [rows] end with a gap already (the one-time code's
     * section, where it is the last of the fields), so no two gaps stand together. Nothing, and no gap, where there is no
     * line.
     */
    private fun addHealthSection(rows: MutableList<IphoneRow>, content: VaultContent, itemId: String) {
        val lines = healthRows(content, itemId)
        if (lines.isEmpty()) return
        addGap(rows, STATUS_GAP)
        rows += lines
        addGap(rows, STATUS_END)
    }

    /** A gap under [id] added to [rows], only after a row that is not a gap: no two gaps stand together. */
    private fun addGap(rows: MutableList<IphoneRow>, id: String) {
        if (rows.lastOrNull() !is IphoneRow.Gap) rows += IphoneRow.Gap(id)
    }

    /**
     * A login's health as Android's page says it, from what the device holds and with no call: its strength (in the
     * error look when weak), how many other logins use the same password and, once known, its breaches, each bad mark in
     * the error look; then when it was last used. A login with no password has no health entry
     * ([VaultContent.itemHealth]) and only says when it was last used, from its age ([VaultContent.loginAges]), where it
     * has one. Each read is asked once for the drawing, the ages only where the health has no entry for [itemId].
     */
    private fun healthRows(content: VaultContent, itemId: String): List<IphoneRow> {
        val line = content.itemHealth()[itemId]
        if (line == null) {
            val age = content.loginAges()[itemId] ?: return emptyList()
            return listOf(usedRow(age.lastUsedAt))
        }
        val rows = ArrayList<IphoneRow>()
        val strength = IphoneText.ph(IphonePlaceholder.ITEM_HEALTH_STRENGTH, line.strength)
        rows += IphoneRow.Line(HEALTH_STRENGTH, strength, if (line.weak) IphoneLineLook.ERROR else IphoneLineLook.QUIET)
        // [reused] counts the other logins with this exact password.
        if (line.reused > 0) {
            val reused = counted(line.reused.toLong(), IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE)
            rows += IphoneRow.Line(HEALTH_REUSED, reused, IphoneLineLook.ERROR)
        }
        line.breaches?.takeIf { it > 0 }?.let {
            val breached = counted(it, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE)
            rows += IphoneRow.Line(HEALTH_BREACHED, breached, IphoneLineLook.ERROR)
        }
        rows += usedRow(line.lastUsedAt)
        return rows
    }

    /**
     * When a login was last used: a quiet line with the day inside its sentence, written the phone's way ([daySlot]), as
     * Android says it; a quiet line where no use was recorded, which is not "never used".
     */
    private fun usedRow(lastUsedAt: Long?): IphoneRow =
        if (lastUsedAt != null) IphoneRow.Line(HEALTH_USED, IphoneText.ph(IphonePlaceholder.ITEM_HEALTH_LAST_USED, daySlot(lastUsedAt)), IphoneLineLook.QUIET)
        else IphoneRow.Line(HEALTH_USED, IphoneSentences.placeholder(IphonePlaceholder.ITEM_HEALTH_NO_USE_RECORD), IphoneLineLook.QUIET)

    /**
     * The initial the page head's tile shows: the first character of the name with the space around it taken off, in
     * capitals (a character of two UTF-16 units kept whole); a middle dot where the name has none. As the list's tile reads it.
     */
    internal fun initial(name: String): String {
        val t = name.trim()
        if (t.isEmpty()) return "\u00B7"
        val end = if (t[0].isHighSurrogate() && t.length > 1 && t[1].isLowSurrogate()) 2 else 1
        return t.substring(0, end).uppercase()
    }

    /** The kind's words, the card's summary, the vault's name and the view-only mark where the item is not editable. */
    private fun kindLine(content: VaultContent, d: ItemDetail): String =
        (listOfNotNull(IphoneVaultRows.kindWords(d.type), d.card?.summary, content.vaultName(d.vaultId)) +
            listOfNotNull(IphoneSentences.placeholder(IphonePlaceholder.ITEM_VIEW_ONLY).shown().takeIf { !d.editable })).joinToString(PARTS)
}
