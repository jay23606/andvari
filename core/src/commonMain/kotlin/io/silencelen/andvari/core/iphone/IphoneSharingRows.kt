package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.DeletedVaultView
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.WaitingChange
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.trust.MemberRole

/**
 * The Sharing page of the open vault, as Android's Sharing page draws its first section: a way back to the list
 * ([IphoneActions.closeSharing]), the page's title, the engine's warning before a share while one stands, the shared vaults offered to this account that wait for an answer
 * with Accept and Decline, the section's title, then each shared vault of the account
 * ([AccountSnapshot.vaults]) in the snapshot's order, with its name, its role line, its state lines, the press of an open
 * ownership offer (Become the owner, Cancel the offer) and the presses that end or bring back the membership (Restore,
 * Delete, Leave), the name field and the press that creates a shared vault, the shared vaults this account deleted
 * recently with Restore, while the contacts are open the press Compare codes of each contact whose codes can be
 * compared ([compareRows]), while the contacts are not open the press that opens the page of the account's people
 * ([peopleRows]), the press that opens the account's links ([linksPress]). Every row is made from the snapshot
 * of this drawing, so a vault that leaves the account's list leaves the page. A name a person or a server chose is shown
 * as one safe line ([ItemText.label]), inside a sentence too.
 */
internal object IphoneSharingRows {
    const val BACK = "vault.sharing.back"
    const val TITLE = "vault.sharing.title"
    const val VAULTS_TITLE = "vault.sharing.vaults.title"
    const val CREATE_NAME = "vault.sharing.create.name"
    const val CREATE = "vault.sharing.create"

    /** The rows of the shared vaults this account deleted recently; a row of one vault carries [DELETED_LIST] and its id. */
    private const val DELETED_LIST = "vault.sharing.deleted"
    const val DELETED_OPEN = "vault.sharing.deleted.open"
    const val DELETED_SAID = "vault.sharing.deleted.said"
    const val DELETED_BACK = "vault.sharing.deleted.back"
    const val DELETED_TITLE = "vault.sharing.deleted.title"
    const val DELETED_NONE = "vault.sharing.deleted.none"
    const val DELETED_LINE = "line"

    /** What a row of one vault carries before the vault's id. */
    private const val VAULT = "vault.sharing.vault"

    /** The title over the shared vaults offered to this account, and what a row of one offer carries before its vault's id. */
    private const val INCOMING = "vault.sharing.incoming"
    const val INCOMING_LINE = "line"
    const val INCOMING_UNCOMPARED = "uncompared"
    const val INCOMING_ACCEPT = "accept"
    const val INCOMING_DECLINE = "decline"

    const val NAME = "name"
    const val NAME_ONCE_ACCEPTED = "nameOnceAccepted"
    const val LOG = "log"
    const val LINK_AGAIN_DETAIL = "linkAgainDetail"
    const val HISTORY_HINT = "historyHint"
    const val OUT_OF_SPACE = "outOfSpace"
    const val OUT_OF_SPACE_WHOSE = "outOfSpace.whose"
    const val DELETED = "deleted"
    const val HELD_UNTIL = "heldUntil"
    const val CHANGE_WAITING = "changeWaiting"
    const val READ_ONLY = "readOnly"
    const val OFFER = "offer"
    const val UNFINISHED_MOVE = "unfinishedMove"

    /**
     * The rows of a change that waits on a vault's row, each a part of its vault's row id: which change it is, the
     * engine's line, the being-sent line, the deletion's question, Delete it now and Withdraw (each followed by the
     * model's number of the change), and what the last act on it said.
     */
    const val WAITING_KIND = "waiting.kind"
    const val WAITING_LINE = "waiting.line"
    const val WAITING_SENDING = "waiting.sending"
    const val WAITING_ASK = "waiting.ask"
    const val WAITING_DELETE_NOW = "waiting.deleteNow"
    const val WAITING_WITHDRAW = "waiting.withdraw"
    const val WAITING_SAID = "waiting.said"

    /** A move stopped on a frozen old vault: the engine's line and the press that closes it, each a part of its vault's row id. */
    const val FROZEN_MOVE = "frozenMove"
    const val FROZEN_MOVE_CLOSE = "frozenMove.close"

    /** The press that confirms on this device the sender a vault's row names, the last part of its vault's row id. */
    const val CONFIRM_SENDER = "confirmSender"

    /** What a line at the top of the page carries before its vault's id: an act's answer whose vault's row is gone. */
    const val PAGE_SAID = "vault.sharing.said"

    /**
     * The presses a change that waits offers, as Android's row offers them: for a deletion, only once its row asks for
     * the person's word ([WaitingChange.asksForWord]), Delete it now and then Keep the vault where it may be withdrawn;
     * for any other change, Withdraw where it may be withdrawn ([WaitingChange.withdrawLabel]).
     */
    internal fun deleteNowOffered(w: WaitingChange): Boolean = w.kind == WaitingKind.DELETION && w.asksForWord

    internal fun withdrawOffered(w: WaitingChange): Boolean =
        w.withdrawLabel != null && (w.kind != WaitingKind.DELETION || w.asksForWord)

    /** The presses that end or bring back a membership, each the last part of its vault's row id. */
    const val RESTORE = "restore"
    const val DELETE = "delete"
    const val LEAVE = "leave"

    /** Restore is offered, as on Android: this account owns the vault and it is deleted. */
    internal fun restoreOffered(v: SharedVaultRow): Boolean = v.role == RoleInVault.OWNER && v.deleted

    /** Delete is offered, as on Android: this account owns the vault, it is not deleted, and it may be written. */
    internal fun deleteOffered(v: SharedVaultRow): Boolean = v.role == RoleInVault.OWNER && !v.deleted && v.writable

    /** Leave is offered, as on Android: this account is a member but not the owner, and was neither removed nor purged. */
    internal fun leaveOffered(v: SharedVaultRow): Boolean =
        v.role != null && v.role != RoleInVault.OWNER && v.log != VaultLogState.REMOVED && v.log != VaultLogState.PURGED

    /** The presses of an open ownership offer, each the part of its vault's row id that the offer's end follows. */
    const val BECOME_OWNER = "becomeOwner"
    const val CANCEL_OFFER = "cancelOffer"

    /** Become the owner is offered, as on Android: the vault has an offer and it is made to this account. */
    internal fun becomeOwnerOffered(v: SharedVaultRow): Boolean = v.offer?.toMe == true

    /** Cancel the offer is offered, as on Android: the vault has an offer made to another, and this account owns it. */
    internal fun cancelOfferOffered(v: SharedVaultRow): Boolean = v.offer?.toMe == false && v.role == RoleInVault.OWNER

    /** The press Rename, and the name field with its said line, Save name and the way out, each the last part of its vault's row id. */
    const val RENAME = "rename"
    const val RENAME_FIELD = "rename.field"
    const val RENAME_SAID = "rename.said"
    const val RENAME_SAVE = "rename.save"
    const val RENAME_CANCEL = "rename.cancel"

    /** Rename is offered, as on Android: this account owns the vault, it may be written, and it is not deleted. */
    internal fun renameOffered(v: SharedVaultRow): Boolean = v.role == RoleInVault.OWNER && v.writable && !v.deleted

    /** The press that opens the move of everything in a vault to a new vault, the last part of its vault's row id. */
    const val MOVE_EVERYTHING = "moveEverything"

    /**
     * Moving everything to a new vault is offered, as on Android: this account owns the vault, it is not deleted, this
     * device can copy its items, and its history is verified, frozen or failed.
     */
    internal fun moveEverythingOffered(v: SharedVaultRow): Boolean =
        v.role == RoleInVault.OWNER && !v.deleted && v.canSaveElsewhere &&
            (v.log == VaultLogState.VERIFIED || v.log == VaultLogState.FROZEN || v.log == VaultLogState.FAILED)

    /** The presses that keep what a vault holds, and the question before a copy with its two answers, each a part of a row id. */
    const val COPY_ITEMS = "copyItems"
    const val REMOVE_FROM_DEVICE = "removeFromDevice"
    const val COPY_ASK = "copyAsk"
    const val COPY_YES = "yes"
    const val COPY_NO = "cancel"

    /** The question before a removal from this device, a part of a row id; its yes and cancel end as the copy's do. */
    const val REMOVE_ASK = "removeAsk"

    /** The question before leaving a vault, a part of a row id; its yes and cancel end as the copy's do, its line [LEAVE_UNDER]. */
    const val LEAVE_ASK = "leaveAsk"

    /** The last part of the id of the line under the question before leaving, after the question's own id. */
    const val LEAVE_UNDER = "under"

    /** The press that opens a vault's members, the last part of its vault's row id. */
    const val MEMBERS = "members"

    /** Members is offered, as on Android: this account has a role in the vault and the vault was not purged. */
    internal fun membersOffered(v: SharedVaultRow): Boolean = v.role != null && v.log != VaultLogState.PURGED

    /** The rows of the open members list: its heading, the one row of its members' entries, the why-line, the quiet line and Close. */
    const val MEMBERS_TITLE = "vault.sharing.members.title"
    const val MEMBERS_LIST = "vault.sharing.members.list"
    const val MEMBERS_INCOMPLETE = "vault.sharing.members.incomplete"
    const val MEMBERS_ADD = "vault.sharing.members.add"
    const val MEMBERS_CLOSE = "vault.sharing.members.close"

    /** The system symbol that leads the words of [MEMBERS_ADD] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_MEMBERS_ADD = "person.badge.plus"

    /**
     * A member's press Change role (a press of the member's menu) and its question, by the model's number of the member;
     * the quiet line of what the role allows.
     */
    const val MEMBER_ROLE = "vault.sharing.members.role"
    const val ROLE_ALLOWS = "allows"

    /** The plain line under a member's removal question, by the question's id: what the removal does and does not do. */
    const val REMOVE_WARNING = "warning"

    /**
     * A member's press Remove and its question, and Remove from the list (presses of the member's menu), by the model's
     * number of the member; the question's press Move everything ends in [MOVE_EVERYTHING].
     */
    const val MEMBER_REMOVE = "vault.sharing.members.remove"
    const val MEMBER_UNLIST = "vault.sharing.members.unlist"

    /** A member's press Make owner (a press of the member's menu) and its question, by the model's number of the member; the question's body line. */
    const val MEMBER_OFFER = "vault.sharing.members.offer"
    const val OFFER_BODY = "body"

    /** What stands between a member's name and their role, as Android joins them. */
    private const val MEMBER_PARTS = "  ·  "

    /** The rows of the engine's warning before a share: its line, the line it names, Cancel and Share now by the model's number of the warning. */
    const val WARNING_LINE = "vault.sharing.warning.line"
    const val WARNING_WHO = "vault.sharing.warning.who"
    const val WARNING_CANCEL = "vault.sharing.warning.cancel"
    const val WARNING_SHARE = "vault.sharing.warning.share"

    /**
     * Android asks first before a copy out of [v], as its Sharing page does: a frozen, failed or withheld history, or a
     * vault in the holding area, whose items may have been changed.
     */
    internal fun warnBeforeSaving(v: SharedVaultRow): Boolean =
        v.log == VaultLogState.FROZEN || v.log == VaultLogState.FAILED || v.log == VaultLogState.WITHHELD || v.heldUntilMs > 0

    /** What stands between the parts of a vault's role line, as Android joins them. */
    private const val PARTS = " · "

    /** The id of [vaultId]'s row that says [part]: the vault's id made safe for a row id ([idPart]), so no two vaults share one. */
    internal fun vaultRowId(vaultId: String, part: String): String = "$VAULT.${idPart(vaultId)}.$part"

    fun rows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // Leaving the page asks nothing of the engine: the way back is never held.
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeSharing() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.SHARING), false, false)
        rows += saidAboveRows(actions)
        rows += warningRows(form, account, actions)
        rows += membersRows(form, account, actions)
        // The offered vaults are drawn once, in the section of prompts above this page.
        rows += IphoneRow.Title(VAULTS_TITLE, IphoneSentences.placeholder(IphonePlaceholder.SHARED_VAULTS), true, false)
        for (v in account.vaults) {
            // One entry that says the vault: its name, and as its second line its role line with its owner under it
            // ([secondLine]). Its other lines and presses stand after it as rows of their own.
            val at = vaultRowId(v.vaultId, NAME)
            rows += form.many(at, listOf(form.shownEntry(at, idPart(v.vaultId), vaultName(v), IphoneText.Plain(secondLine(v)))))
            rows += stateLines(v)
            rows += waitingRows(form, v, actions)
            rows += membersPress(form, v, actions)
            rows += offerRows(form, v, actions)
            rows += renameRows(form, v, actions)
            rows += moveRows(form, v, actions)
            rows += endRows(form, v, actions)
        }
        rows += createRows(form, actions)
        rows += deletedRows(form, actions)
        rows += compareRows(form, account, actions)
        rows += peopleRows(form, account, actions)
        rows += linksPress(form, actions)
        return rows
    }

    /**
     * The engine's warning before a share with a person whose codes were not compared ([AccountSnapshot.shareWarning]),
     * directly under the page's title while it stands, as Android draws it: the engine's line in the error look; one
     * plain line with the vault's name, the person's label and the role's word, each name as one safe line; Cancel
     * ([IphoneActions.cancelUncomparedShare]) and Share now ([IphoneActions.confirmUncomparedShare]), both enabled while
     * nothing is busy and no ask of the page runs. The presses' ids carry the model's own number of the warning object
     * ([IphoneActions.warningNumber]), and the drawing is handed over ([IphoneActions.warningDrawn]), as Share now
     * asks only once the warning has stood for the hold since its first drawing.
     */
    private fun warningRows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val w = account.shareWarning ?: return emptyList()
        val number = actions.warningNumber(w)
        actions.warningDrawn(number)
        val free = actions.sharingCreateFree
        val role = if (w.role == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER
        val who = label(w.vaultName) + MEMBER_PARTS + label(w.label) + MEMBER_PARTS + roleWord(role)
        return listOf(
            IphoneRow.Line(WARNING_LINE, IphoneText.of(CopyKey.UNCOMPARED_WARNING), IphoneLineLook.ERROR),
            IphoneRow.Line(WARNING_WHO, IphoneText.Plain(who), IphoneLineLook.PLAIN),
            form.press("$WARNING_CANCEL.$number", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.cancelUncomparedShare(number)
                run.done()
            },
            form.press("$WARNING_SHARE.$number", IphoneSentences.placeholder(IphonePlaceholder.LINK_RELEASE_SHARE), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.confirmUncomparedShare(number) { run.done() }
            },
        )
    }

    /**
     * Under the page's title, what an act on a vault's row answered where that row is gone since
     * ([IphoneActions.sharingSaidAbove]), so a finished deletion or withdrawal is still said: the plain look where it
     * means done, else the error look. Each line's id carries its vault's id ([idPart]).
     */
    private fun saidAboveRows(actions: IphoneActions): List<IphoneRow> = actions.sharingSaidAbove().mapNotNull { (vaultId, said) ->
        IphoneSentences.said(said)?.let {
            IphoneRow.Line("$PAGE_SAID.${idPart(vaultId)}", it, if (said.result?.done == true) IphoneLineLook.PLAIN else IphoneLineLook.ERROR)
        }
    }

    /** The press that opens the account's links, whose page ([IphoneLinksRows]) stands in this page's place while they stand. */
    const val LINKS = "vault.sharing.links"

    /**
     * Android's quiet press that opens the engine's links screen ([IphoneActions.openLinks]), enabled while nothing is
     * busy and no ask of the page runs. While the links stand the rows draw their own page in place of this one.
     */
    private fun linksPress(form: IphoneForm, actions: IphoneActions): IphoneRow =
        form.press(LINKS, IphoneSentences.placeholder(IphonePlaceholder.LINKS), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList()) { _, run ->
            actions.openLinks { run.done() }
        }

    /** The title over the contacts whose codes can be compared, and what a row of one carries before its place. */
    const val COMPARE_TITLE = "vault.sharing.compare.title"
    private const val COMPARE_AT = "vault.sharing.compare"
    const val COMPARE_WHO = "who"

    /**
     * While the account's contacts are open, the contacts Android offers Compare codes for (the comparison can be opened
     * and the codes were not compared yet), under Android's title of its section of people: each contact's label as one
     * safe line and the press that opens the comparison with them ([IphoneActions.openCompare]), enabled while nothing is
     * busy, no ask of the page runs and no warning before a share stands. The ids carry the contact's own number
     * ([IphoneActions.compareNumber]), never a place in the group, a person's id or name, so that a kept press opens only
     * the contact it was drawn for. Nothing is drawn where no contact is offered.
     */
    private fun compareRows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val open = account.contacts ?: return emptyList()
        val seen = HashSet<String>()
        val offered = open.contacts.filter { it.canCompare && !it.compared && seen.add(it.userId) }
        if (offered.isEmpty()) return emptyList()
        val free = actions.sharingCreateFree && account.shareWarning == null
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(COMPARE_TITLE, IphoneSentences.placeholder(IphonePlaceholder.PEOPLE), true, false)
        for (c in offered) {
            val n = actions.compareNumber(c)
            rows += IphoneRow.Line("${compareRowId(n)}.$COMPARE_WHO", IphoneText.Plain(label(c.label)), IphoneLineLook.PLAIN)
            rows += comparePress(form, n, free, actions)
        }
        return rows
    }

    /** The id of the press Compare codes of the contact of number [number] ([IphoneActions.compareNumber]). */
    internal fun compareRowId(number: Long): String = "$COMPARE_AT.$number"

    /**
     * The press Compare codes of the contact of number [number], enabled where [enabled], which opens the comparison with
     * that contact ([IphoneActions.openCompare]); the Sharing page and the page of the people draw the same press.
     */
    internal fun comparePress(form: IphoneForm, number: Long, enabled: Boolean, actions: IphoneActions): IphoneRow =
        form.press(compareRowId(number), IphoneText.of(CopyKey.COMPARE_CODES), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.openCompare(number) { run.done() }
        }

    /** The quiet press that opens the page of the account's people. */
    const val PEOPLE_OPEN = "vault.sharing.people"

    /**
     * Where the contacts are not open, the quiet press that opens the account's people as a page of their own
     * ([IphoneActions.openPeople], [IphonePeopleRows]), as Android opens its section of people by one press. It is
     * enabled while nothing is busy, no ask of the page runs and no vault's members are open: contacts opened under a
     * vault's members are drawn there instead ([addRows], [compareRows]).
     */
    private fun peopleRows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        if (account.contacts != null) return emptyList()
        val enabled = actions.sharingCreateFree && account.members == null
        return listOf(
            form.press(PEOPLE_OPEN, IphoneSentences.placeholder(IphonePlaceholder.PEOPLE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.openPeople { run.done() }
            },
        )
    }

    /**
     * A shared vault offered to this account that waits for the person's answer, as Android draws this prompt, in the
     * section of prompts above the vault's pages ([IphoneVaultRows]): its line (the person's label and the vault's name
     * each as one safe line), Accept and Decline. A press answers the very prompt object it was drawn from, only while
     * that object stands ([IphoneActions.acceptIncomingVault], [IphoneActions.declineIncomingVault]); the rows' ids carry
     * the object's own number ([IphoneActions.incomingNumber]) after its asking; both are enabled by [free], the look of
     * that section's answers.
     */
    internal fun incomingRows(form: IphoneForm, p: AccountPrompt.IncomingVault, free: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // The prompt object's own number follows its asking: a renewed prompt of the same asking gets new ids.
        val at = "$INCOMING.${idPart(p.vaultId)}.${p.addSeq}.${actions.incomingNumber(p)}"
        rows += IphoneRow.Line("$at.$INCOMING_LINE", line(p.line), IphoneLineLook.PLAIN)
        // A sender whose codes were not compared on this account: said under the line, before Accept.
        if (!p.compared) rows += IphoneRow.Line("$at.$INCOMING_UNCOMPARED", IphoneText.ph(IphonePlaceholder.INCOMING_UNCOMPARED), IphoneLineLook.CAUTION)
        rows += form.press("$at.$INCOMING_ACCEPT", IphoneText.of(CopyKey.INCOMING_ACCEPT), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.acceptIncomingVault(p) { run.done() }
        }
        rows += form.press("$at.$INCOMING_DECLINE", IphoneText.of(CopyKey.INCOMING_DECLINE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.declineIncomingVault(p) { run.done() }
        }
        return rows
    }

    /**
     * The engine's members screen ([AccountSnapshot.members]), read only, at the top of the page while it stands, as
     * Android draws it: the heading naming the vault, marked in brackets where the list may be incomplete; one row of
     * entries ([MEMBERS_LIST]), each member in the engine's order: the person as Android names them, their role as its
     * mark, a deleted member's line as its second line, and, for the first row of each user only, its menu
     * ([IphoneForm.menuEntry]) of the member's presses under today's conditions: Remove from the list ([unlistPress]),
     * Change role ([roleRows]), Remove ([removeRows]) and Make owner ([offerRows]); a later row of the same user only
     * says. A press whose question stands for the member is left out of its menu, and the question stands after the
     * entries as the system's alert, naming the member. Then the
     * approved line why the list may be incomplete; where the list can be managed and the contacts are not open, the
     * quiet press that opens them ([IphoneActions.addSomeone]), enabled as Close is, and where they are open, in its
     * place, a press per contact who can be added ([addRows]); and Close ([IphoneActions.closeMembers]), enabled while nothing is busy and no ask of
     * the page runs. A member's entry, its presses and its question carry the model's number of the member
     * ([IphoneActions.memberNumber]), never a person's id or name, so that a press kept from an earlier list means the
     * member it was drawn for wherever that member now stands.
     */
    private fun membersRows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val screen = account.members ?: run {
            actions.addDrawn(emptyList())
            return emptyList()
        }
        val rows = ArrayList<IphoneRow>()
        val name = NameSlot.of(screen.vault.name?.let { label(it) }, IphoneText.ph(IphonePlaceholder.VAULT_NAME_IN_LINE_NOT_KNOWN))
        val heading = IphoneText.phNamed(IphonePlaceholder.VAULT_MEMBERS_OF, name)
        val title = if (!screen.mayBeIncomplete) heading else IphoneText.Plain(heading.shown() + " (" + IphoneText.of(CopyKey.MEMBERS_MAY_BE_INCOMPLETE).shown() + ")")
        // The heading carries the vault's name: it is drawn as written, never in capitals.
        rows += IphoneRow.Title(MEMBERS_TITLE, title, true, false, asWritten = true)
        val users = HashSet<String>()
        val entries = ArrayList<IphoneEntry>()
        val asks = ArrayList<IphoneRow.Ask>()
        screen.members.forEachIndexed { n, m ->
            val first = users.add(m.userId)
            val number = actions.memberNumber(m)
            val title = IphoneText.Plain(personLine(m.who))
            val detail = m.deletedLine?.let { line(it) }
            val mark = IphoneText.Plain(roleWord(m.role))
            if (!first) {
                // A later row of a user already drawn: it says, under an id of its own, and offers nothing.
                entries += form.shownEntry(MEMBERS_LIST, "$number.$n", title, detail, mark = mark)
                return@forEachIndexed
            }
            val entry = number.toString()
            val menu = ArrayList<IphoneRow.Press>()
            if (m.deletedLine != null) menu += unlistPress(form, entry, m, actions)
            for (r in listOfNotNull(roleRows(form, screen, m, entry, actions), removeRows(form, screen, m, entry, actions), offerRows(form, screen, m, entry, actions))) {
                when (r) {
                    is IphoneRow.Press -> menu += r
                    is IphoneRow.Ask -> asks += r
                    else -> Unit
                }
            }
            entries += form.menuEntry(MEMBERS_LIST, entry, title, detail, mark = mark, menu = menu)
        }
        rows += form.many(MEMBERS_LIST, entries)
        rows += asks
        if (screen.mayBeIncomplete) rows += IphoneRow.Line(MEMBERS_INCOMPLETE, IphoneText.Plain(IphoneApproved.MEMBERS_MAY_BE_INCOMPLETE_WHY), IphoneLineLook.QUIET)
        val open = account.contacts
        if (screen.canManage && open == null) {
            rows += form.press(MEMBERS_ADD, IphoneSentences.placeholder(IphonePlaceholder.VAULT_ADD_MEMBER), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList(), emptyList(), symbol = SYMBOL_MEMBERS_ADD) { _, run ->
                actions.addSomeone { run.done() }
            }
        }
        rows += if (screen.canManage && open != null) addRows(form, screen, open, actions) else {
            actions.addDrawn(emptyList())
            emptyList()
        }
        rows += form.press(MEMBERS_CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList()) { _, run ->
            actions.closeMembers()
            run.done()
        }
        return rows
    }

    /**
     * With the contacts open under a list that can be managed, in the opening press's place, as Android draws it: for each
     * contact who is not a member of the vault, in the contacts' order and once per person, the quiet press that adds them
     * as a reader, their label made one safe line. The ids carry the model's own number of the contact under this vault
     * ([IphoneActions.contactNumber]), never a person's id or name; each press is enabled while nothing is busy and no ask
     * of the page runs, and asks only once it has stood for its contact for the hold ([IphoneActions.addContact]); the
     * numbers go to the model as the presses of this drawing ([IphoneActions.addDrawn]).
     */
    private fun addRows(form: IphoneForm, screen: MembersScreen, open: ContactsScreen, actions: IphoneActions): List<IphoneRow> {
        val inVault = screen.members.map { it.userId }.toSet()
        val seen = HashSet<String>()
        val drawn = ArrayList<Long>()
        val rows = ArrayList<IphoneRow>()
        for (c in open.contacts) {
            if (c.userId in inVault || !seen.add(c.userId)) continue
            val number = actions.contactNumber(screen.vault.vaultId, c)
            drawn += number
            rows += form.press("$MEMBERS_ADD.$number", IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, label(c.label)), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList()) { _, run ->
                actions.addContact(number) { run.done() }
            }
        }
        actions.addDrawn(drawn)
        return rows
    }

    /**
     * The press Change role of [m], a press of the menu of its entry [entry], only under Android's condition (the list can
     * be managed, and [m] is not this account nor deleted by the operator), marked destructive where it would lower the
     * role (a writer becoming a reader); it is enabled while nothing is busy, no ask of the page runs and [m] is not an
     * owner, and it only opens the question ([IphoneActions.changeRole]). Where that question stands for [m]
     * ([IphoneActions.roleChangeAsked]), the question is answered in the press's stead, drawn over the page as the
     * system's alert, as Android asks it: the person and the role they would hold, then, quiet, what that role allows; its
     * yes ([IphoneActions.confirmRoleChange]) and its cancel ([IphoneActions.cancelRoleChange]). The ids carry the model's
     * own number of the member ([IphoneActions.memberNumber]), never a person's id or name. Null where nothing is offered.
     */
    private fun roleRows(form: IphoneForm, screen: MembersScreen, m: MemberRow, entry: String, actions: IphoneActions): IphoneRow? {
        if (!screen.canManage || m.who is PersonName.You || m.deletedByOperator) return null
        val number = actions.memberNumber(m)
        val at = "$MEMBER_ROLE.$number"
        val free = actions.sharingCreateFree
        val asked = actions.roleChangeAsked
        if (asked != null && asked.first == number) {
            val next = asked.second
            val nextRole = if (next == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER
            val yes = form.press("$at.$COPY_YES", IphoneSentences.placeholder(IphonePlaceholder.ROLE_CHANGE_CONFIRM), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.confirmRoleChange(number) { run.done() }
            }
            val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.cancelRoleChange(number)
                run.done()
            }
            val (question, allows) = roleChangeQuestion(personLine(m.who), nextRole, "$at.$ROLE_ALLOWS")
            return IphoneRow.Ask(at, question, listOf(allows), yes, no, true)
        }
        val lowers = m.role == RoleInVault.WRITER
        return form.menuPress(MEMBERS_LIST, entry, at, IphoneSentences.placeholder(IphonePlaceholder.LINK_ROLE_SWITCH), lowers, free && m.role != RoleInVault.OWNER, emptyList()) { _, run ->
            actions.changeRole(number)
            run.done()
        }
    }

    /**
     * The press Remove of [m], in the menu of its entry [entry] directly after its press Change role and under the same
     * condition, marked destructive; it is enabled while nothing is busy and no ask of the page runs, an owner too, as on
     * Android, and it only opens the question ([IphoneActions.removeMember]). Where that question stands for [m]
     * ([IphoneActions.memberRemoveAsked]), the question is answered in the press's stead, drawn over the page as the
     * system's alert: the question naming the person, the engine's warning as a plain line under it, then the press Move
     * everything, quiet as Android draws it beside Cancel and enabled as the yes is, which closes the question and opens
     * the move's page for [m], the row it was drawn with ([IphoneActions.moveEverythingRemoving]); its yes
     * ([IphoneActions.confirmRemoveMember]) and its cancel ([IphoneActions.cancelRemoveMember]). Null where nothing is
     * offered.
     */
    private fun removeRows(form: IphoneForm, screen: MembersScreen, m: MemberRow, entry: String, actions: IphoneActions): IphoneRow? {
        if (!screen.canManage || m.who is PersonName.You || m.deletedByOperator) return null
        val number = actions.memberNumber(m)
        val at = "$MEMBER_REMOVE.$number"
        val free = actions.sharingCreateFree
        if (actions.memberRemoveAsked == number) {
            val yes = form.press("$at.$COPY_YES", IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER), null, IphonePressStyle.DANGER, free, false, emptyList()) { _, run ->
                actions.confirmRemoveMember(number) { run.done() }
            }
            val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.cancelRemoveMember(number)
                run.done()
            }
            val more = form.press("$at.$MOVE_EVERYTHING", IphoneText.of(CopyKey.MOVE_EVERYTHING), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.moveEverythingRemoving(number, m) { run.done() }
            }
            val (question, warning) = memberRemoveQuestion(personLine(m.who), "$at.$REMOVE_WARNING")
            return IphoneRow.Ask(at, question, listOf(warning, more), yes, no, true)
        }
        return form.menuPress(MEMBERS_LIST, entry, at, IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER), true, free, emptyList()) { _, run ->
            actions.removeMember(number)
            run.done()
        }
    }

    /**
     * The question before the removal of [who] (a person's line), as Android asks it: the person, and the line of id
     * [warningId] under it with the engine's warning. The line is plain, not quiet: a line that says what the yes does
     * is read as it stands.
     */
    internal fun memberRemoveQuestion(who: String, warningId: String): Pair<IphoneText, IphoneRow.Line> =
        IphoneText.ph(IphonePlaceholder.VAULT_REMOVE_MEMBER_ASK, who) to
            IphoneRow.Line(warningId, IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING), IphoneLineLook.PLAIN)

    /**
     * The question before a change of the role of [who] (a person's line) to [role], as Android asks it: the person and
     * the role they would hold, and the quiet line of id [allowsId] of what that role allows.
     */
    internal fun roleChangeQuestion(who: String, role: RoleInVault, allowsId: String): Pair<IphoneText, IphoneRow.Line> {
        val allows = IphoneSentences.placeholder(if (role == RoleInVault.WRITER) IphonePlaceholder.ROLE_WRITER_ALLOWS else IphonePlaceholder.ROLE_READER_ALLOWS)
        return IphoneText.ph(IphonePlaceholder.ROLE_CHANGE_ASK, who, roleWord(role)) to IphoneRow.Line(allowsId, allows, IphoneLineLook.QUIET)
    }

    /**
     * The press Make owner of [m], in the menu of its entry [entry] directly after its press Remove and under the same
     * condition, marked destructive (the vault is handed over); it is enabled while nothing is busy, no ask of the page
     * runs and [m] is not an owner, and it only opens the question ([IphoneActions.makeOwner]). Where that question stands
     * for [m] ([IphoneActions.ownershipOfferAsked]), the question is answered in the press's stead, drawn over the page as
     * the system's alert, as Android asks it: the approved title with the person and the vault's name each in its slot, as
     * the note of an open offer names them, then the approved body; its yes with the approved words naming the person
     * ([IphoneActions.confirmOwnershipOffer]) and its cancel ([IphoneActions.cancelOwnershipOffer]). Null where nothing is
     * offered.
     */
    private fun offerRows(form: IphoneForm, screen: MembersScreen, m: MemberRow, entry: String, actions: IphoneActions): IphoneRow? {
        if (!screen.canManage || m.who is PersonName.You || m.deletedByOperator) return null
        val number = actions.memberNumber(m)
        val at = "$MEMBER_OFFER.$number"
        val free = actions.sharingCreateFree && m.role != RoleInVault.OWNER
        if (actions.ownershipOfferAsked == number) {
            val person = personLine(m.who)
            val yes = form.press("$at.$COPY_YES", IphoneText.approved(IphoneApproved.OWNERSHIP_OFFER_ASK, person), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.confirmOwnershipOffer(number) { run.done() }
            }
            val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.cancelOwnershipOffer(number)
                run.done()
            }
            val title = IphoneText.approvedNamed(
                IphoneApproved.OWNERSHIP_OFFER_TITLE,
                NameSlot.said(person),
                NameSlot.of(screen.vault.name?.let { label(it) }, IphoneText.ph(IphonePlaceholder.VAULT_NAME_IN_LINE_NOT_KNOWN)),
            )
            val body = IphoneRow.Line("$at.$OFFER_BODY", IphoneText.Plain(IphoneApproved.OWNERSHIP_OFFER_BODY), IphoneLineLook.PLAIN)
            return IphoneRow.Ask(at, title, listOf(body), yes, no, true)
        }
        return form.menuPress(MEMBERS_LIST, entry, at, IphoneSentences.placeholder(IphonePlaceholder.VAULT_OFFER_OWNERSHIP), true, free, emptyList()) { _, run ->
            actions.makeOwner(number)
            run.done()
        }
    }

    /**
     * Remove from the list, first in the menu of the entry [entry] of [m], whose line says the operator deleted their
     * account, as Android offers it, marked destructive; it is enabled while nothing is busy and no ask of the page runs,
     * and it asks the engine at one tap for that very member, while it is still so deleted ([IphoneActions.unlistMember]).
     * It asks no question first, as on Android: the dialog of the member's menu, titled with the member, is its step.
     */
    private fun unlistPress(form: IphoneForm, entry: String, m: MemberRow, actions: IphoneActions): IphoneRow.Press {
        val number = actions.memberNumber(m)
        return form.menuPress(MEMBERS_LIST, entry, "$MEMBER_UNLIST.$number", IphoneText.of(CopyKey.REMOVE_FROM_THE_LIST), true, actions.sharingCreateFree, emptyList()) { _, run ->
            actions.unlistMember(number) { run.done() }
        }
    }

    /**
     * The press Members of [v], first among its presses, only under Android's condition ([membersOffered]) and in Android's
     * quieter look; no question comes first, as on Android. It acts on the row that stands then for the same vault, only
     * while the condition still holds there ([IphoneActions.openMembers]); it is enabled while nothing is busy and no ask
     * of the page runs.
     */
    private fun membersPress(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        if (!membersOffered(v)) return emptyList()
        val vaultId = v.vaultId
        return listOf(
            form.press(vaultRowId(vaultId, MEMBERS), IphoneSentences.placeholder(IphonePlaceholder.VAULT_MEMBERS), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList()) { _, run ->
                actions.openMembers(vaultId) { run.done() }
            },
        )
    }

    /**
     * The press of [v]'s open ownership offer, after its state lines and before the presses that end the membership, as
     * Android draws it: Become the owner in the second look where the offer is made to this account, Cancel the offer in
     * the quieter look where this account owns the vault and made the offer to another. No question comes first, as on
     * Android. The row's id carries the offer's end after its part, so a renewed offer's press never shares an id with an
     * earlier one; a press acts on the row that stands then for the same vault, only while its condition still holds there
     * and the standing offer has the same end ([IphoneActions.acceptOwnership], [IphoneActions.cancelOffer]); each is
     * enabled while nothing is busy and no ask of the page runs.
     */
    private fun offerRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        val offer = v.offer ?: return emptyList()
        val vaultId = v.vaultId
        val ends = offer.expiresAtMs
        val free = actions.sharingCreateFree
        return when {
            becomeOwnerOffered(v) -> listOf(
                form.press(vaultRowId(vaultId, BECOME_OWNER) + "." + ends, IphoneSentences.placeholder(IphonePlaceholder.VAULT_ACCEPT_OWNERSHIP), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                    actions.acceptOwnership(vaultId, ends) { run.done() }
                },
            )
            cancelOfferOffered(v) -> listOf(
                form.press(vaultRowId(vaultId, CANCEL_OFFER) + "." + ends, IphoneSentences.placeholder(IphonePlaceholder.VAULT_CANCEL_OFFER), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                    actions.cancelOffer(vaultId, ends) { run.done() }
                },
            )
            else -> emptyList()
        }
    }

    /**
     * The rename of [v], as Android offers it to the vault's owner ([renameOffered]; the page stands only for an open
     * content). Closed: Rename in the quieter look ([IphoneActions.openRename]). Open for [v]
     * ([IphoneActions.renameOpen]): the name field, starting with the vault's present name; what the content said to the
     * last Save name, under the field, a name a person or the server chose as one safe line; Save name, which sends the
     * field's text ([IphoneActions.renameVault]), so a blank name asks nothing; and the way out
     * ([IphoneActions.cancelRename]). Rename and Save name are enabled while nothing is busy and no ask of the page runs;
     * a done answer closes the field and empties it.
     */
    private fun renameRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        if (!renameOffered(v)) return emptyList()
        val vaultId = v.vaultId
        val free = actions.sharingCreateFree
        if (actions.renameOpen != vaultId) {
            return listOf(
                form.press(vaultRowId(vaultId, RENAME), IphoneSentences.placeholder(IphonePlaceholder.VAULT_RENAME), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                    actions.openRename(vaultId)
                    run.done()
                },
            )
        }
        val field = vaultRowId(vaultId, RENAME_FIELD)
        val present = v.name.orEmpty()
        val rows = ArrayList<IphoneRow>()
        rows += form.input(field, IphoneSentences.placeholder(IphonePlaceholder.VAULT_NAME_FIELD), IphoneInputKind.NAME, false, false, false, false, null, start = { present })
        when (val said = actions.renameSaid) {
            is ActionResult.Failed -> rows += IphoneRow.Line(vaultRowId(vaultId, RENAME_SAID), IphoneText.Plain(label(said.message)), IphoneLineLook.ERROR)
            is ActionResult.NotDone -> {
                val text = said.message?.let { IphoneText.Plain(label(it)) } ?: IphoneSentences.placeholder(IphonePlaceholder.VAULT_RENAME_NOT_DONE)
                rows += IphoneRow.Line(vaultRowId(vaultId, RENAME_SAID), text, IphoneLineLook.ERROR)
            }
            else -> {}
        }
        rows += form.press(vaultRowId(vaultId, RENAME_SAVE), IphoneSentences.placeholder(IphonePlaceholder.VAULT_RENAME_SAVE), null, IphonePressStyle.QUIET, free, false, listOf(field)) { typed, run ->
            actions.renameVault(vaultId, typed[field].orEmpty()) { r -> if (r == ActionResult.Ok) run.answered(listOf(field)) else run.done() }
        }
        // The way out is off while the Save is awaited, as Android turns it off while busy: its answer is still told.
        rows += form.press(vaultRowId(vaultId, RENAME_CANCEL), IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.cancelRename(vaultId)
            run.done()
        }
        return rows
    }

    /**
     * Move everything to a new vault, under [v] where Android offers it ([moveEverythingOffered]), in the quiet look: the
     * engine opens the move's page for the row that stands for that vault at the tap ([IphoneActions.openMoveEverything]),
     * and a refusal is said as the page's other answers are. Enabled while nothing is busy, no ask of the page runs, no
     * name field stands open and no move asked from the move's page runs ([IphoneActions.moveRuns]).
     */
    private fun moveRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        if (!moveEverythingOffered(v)) return emptyList()
        val vaultId = v.vaultId
        val enabled = actions.sharingCreateFree && actions.renameOpen == null && !actions.moveRuns
        return listOf(
            form.press(vaultRowId(vaultId, MOVE_EVERYTHING), IphoneText.of(CopyKey.MOVE_EVERYTHING), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.openMoveEverything(vaultId) { run.done() }
            },
        )
    }

    /**
     * The presses that end or bring back this account's membership of [v], after its state lines, each only under
     * Android's condition and in Android's quieter look: Restore, Delete this vault, Leave this vault. Restore and Delete
     * act at once, as on Android: each acts on the row that stands then for the same vault, and only while its condition
     * still holds there ([IphoneActions.restoreVault], [IphoneActions.deleteVault]). Leave opens its question first
     * ([leaveRows]): leaving takes this account out of the vault on the server at once, and only the
     * vault's owner can add it back. Each press is enabled while nothing is busy and no ask of the page runs.
     */
    private fun endRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        val vaultId = v.vaultId
        val free = actions.sharingCreateFree
        val rows = ArrayList<IphoneRow>()
        fun end(part: String, placeholder: IphonePlaceholder, ask: (String, (VaultActionResult?) -> Unit) -> Unit) {
            rows += form.press(vaultRowId(vaultId, part), IphoneSentences.placeholder(placeholder), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                ask(vaultId) { run.done() }
            }
        }
        if (restoreOffered(v)) end(RESTORE, IphonePlaceholder.VAULT_RESTORE, actions::restoreVault)
        rows += keepRows(form, v, actions)
        if (deleteOffered(v)) end(DELETE, IphonePlaceholder.VAULT_DELETE, actions::deleteVault)
        if (leaveOffered(v)) rows += leaveRows(form, v, actions)
        return rows
    }

    /**
     * Leave this vault, for [v] that offers leaving, in the end presses' quieter look: the press opens the question
     * before leaving ([IphoneActions.leaveVault]) and asks the engine nothing. Where that question stands for [v]
     * ([IphoneActions.leaveAsked]), it stands in the press's place, drawn in place: the question that names the vault
     * ([leaveQuestion]), one quiet line under it, its yes in the danger look ([IphoneActions.confirmLeaveVault]),
     * enabled as the page's other presses are, and its cancel ([IphoneActions.cancelLeaveVault]), always enabled.
     */
    private fun leaveRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        val vaultId = v.vaultId
        val free = actions.sharingCreateFree
        if (actions.leaveAsked != vaultId) {
            return listOf(
                form.press(vaultRowId(vaultId, LEAVE), IphoneSentences.placeholder(IphonePlaceholder.VAULT_LEAVE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                    actions.leaveVault(vaultId)
                    run.done()
                },
            )
        }
        val at = vaultRowId(vaultId, LEAVE_ASK)
        val yes = form.press("$at.$COPY_YES", IphoneSentences.placeholder(IphonePlaceholder.VAULT_LEAVE_YES), null, IphonePressStyle.DANGER, free, false, emptyList()) { _, run ->
            actions.confirmLeaveVault(vaultId) { run.done() }
        }
        val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            actions.cancelLeaveVault(vaultId)
            run.done()
        }
        val under = IphoneRow.Line("$at.$LEAVE_UNDER", IphoneSentences.placeholder(IphonePlaceholder.VAULT_LEAVE_UNDER), IphoneLineLook.QUIET)
        return listOf(IphoneRow.Ask(at, leaveQuestion(v), listOf(under), yes, no, false))
    }

    /**
     * The question before leaving [v]: the one that names the vault where its row has a name, quoted once by the
     * sentence; else the one without a name.
     */
    internal fun leaveQuestion(v: SharedVaultRow): IphoneText {
        val name = v.name?.let { label(it) }
        if (name.isNullOrBlank()) return IphoneSentences.placeholder(IphonePlaceholder.VAULT_LEAVE_QUESTION_UNNAMED)
        return IphoneText.phNamed(IphonePlaceholder.VAULT_LEAVE_QUESTION, NameSlot.of(name, IphoneText.ph(IphonePlaceholder.VAULT_LEAVE_QUESTION_UNNAMED)))
    }

    /**
     * The presses that keep what [v] holds, between Restore and the presses that end the membership, as Android draws
     * them, each in the quieter look: Copy its items to the personal vault, only while the row offers the copy
     * ([IphoneActions.saveItemsElsewhere]), and Remove from this device, only while the row offers it
     * ([IphoneActions.removeFromThisDevice]), which opens a question first, unlike Android: the copy this device keeps
     * can be the only one left. Where the question before a copy stands for [v] ([IphoneActions.saveElsewhereAsked]), it
     * stands in the copy press's place: the engine's line that asks, its yes ([IphoneActions.confirmSaveItemsElsewhere])
     * and its cancel ([IphoneActions.cancelSaveItemsElsewhere]). Where the question before a removal stands for [v]
     * ([IphoneActions.removeAsked]), it stands in the removal press's place: Android's question before a held copy is
     * removed, its yes in the danger look ([IphoneActions.confirmRemoveFromThisDevice]) and its cancel
     * ([IphoneActions.cancelRemoveFromThisDevice]). Each press acts on the row that stands then for the same vault; all
     * but the cancels are enabled while nothing is busy and no ask of the page runs.
     */
    private fun keepRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        val vaultId = v.vaultId
        val free = actions.sharingCreateFree
        val rows = ArrayList<IphoneRow>()
        val copyLabel = IphoneSentences.placeholder(IphonePlaceholder.VAULT_SAVE_ELSEWHERE)
        if (v.canSaveElsewhere && actions.saveElsewhereAsked == vaultId) {
            val at = vaultRowId(vaultId, COPY_ASK)
            val yes = form.press("$at.$COPY_YES", copyLabel, null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                actions.confirmSaveItemsElsewhere(vaultId) { run.done() }
            }
            val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.cancelSaveItemsElsewhere(vaultId)
                run.done()
            }
            rows += IphoneRow.Ask(at, IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY), emptyList(), yes, no, false)
        } else if (v.canSaveElsewhere) {
            rows += form.press(vaultRowId(vaultId, COPY_ITEMS), copyLabel, null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.saveItemsElsewhere(vaultId) { run.done() }
            }
        }
        val removeLabel = IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE)
        if (v.canRemoveFromDevice && actions.removeAsked == vaultId) {
            val at = vaultRowId(vaultId, REMOVE_ASK)
            val lost = v.lostWithCopy
            val yes = form.press(removeYesId(at, lost), removeLabel, null, IphonePressStyle.DANGER, free, false, emptyList()) { _, run ->
                actions.confirmRemoveFromThisDevice(vaultId, lost)
                run.done()
            }
            val no = form.press("$at.$COPY_NO", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.cancelRemoveFromThisDevice(vaultId)
                run.done()
            }
            rows += IphoneRow.Ask(at, removeQuestion(lost), emptyList(), yes, no, false)
        } else if (v.canRemoveFromDevice) {
            rows += form.press(vaultRowId(vaultId, REMOVE_FROM_DEVICE), removeLabel, null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.removeFromThisDevice(vaultId)
                run.done()
            }
        }
        return rows
    }

    /**
     * The question before a held copy is removed from this device, by Android's rule: the plain question where no change
     * made on this device would be lost with the copy ([lost] 0 or less), else the one that names the one change or how
     * many. Every question before such a removal is made by it.
     */
    internal fun removeQuestion(lost: Int): IphoneText =
        if (lost <= 0) IphoneSentences.placeholder(IphonePlaceholder.HELD_REMOVE_CONFIRM)
        else counted(lost.toLong(), IphonePlaceholder.HELD_REMOVE_CONFIRM_WAITING, IphonePlaceholder.HELD_REMOVE_CONFIRM_WAITING_ONE)

    /**
     * The id of the yes of a question before a held copy's removal drawn at [at] for [lost] changes lost with the copy:
     * the count is part of it ([lost] 0 or less is none), so a yes drawn under one count is a press the rows no longer
     * offer once another count stands, and a tap of it does nothing while the rows are read again.
     */
    internal fun removeYesId(at: String, lost: Int): String =
        if (lost <= 0) "$at.$COPY_YES" else "$at.$COPY_YES.$lost"

    /**
     * Android's name field and its press that creates a shared vault. The press sends the field's text
     * ([IphoneActions.createSharedVault]); a blank name holds no text the form sends, so such a press asks nothing and
     * says nothing. It is enabled while nothing is busy and no create runs, and drawn busy while one does. A done answer
     * empties the field, as on Android; any other answer, a fault or a late answer keeps the typed name.
     */
    private fun createRows(form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        val field = form.input(CREATE_NAME, IphoneSentences.placeholder(IphonePlaceholder.VAULT_NAME_FIELD), IphoneInputKind.NAME, false, false, false, false, null)
        val creating = actions.sharingCreating
        val press = form.press(
            CREATE,
            IphoneSentences.placeholder(IphonePlaceholder.VAULT_CREATE),
            null,
            IphonePressStyle.SECOND,
            !creating && actions.sharingCreateFree,
            creating,
            listOf(CREATE_NAME),
        ) { typed, run ->
            actions.createSharedVault(typed[CREATE_NAME].orEmpty()) { r -> if (r != null && r.done) run.answered(listOf(CREATE_NAME)) else run.done() }
        }
        return listOf(field, press)
    }

    /**
     * The shared vaults this account deleted that are still in their grace, as Android's Sharing page ends with them.
     * Closed: one press in the quiet look that reads them ([IphoneActions.openDeletedVaults]), and under it, in the error
     * look, what the content said when it did not open them. Open: Back in the quiet look
     * ([IphoneActions.closeDeletedVaults]), the title, a line where the list is empty, and per vault, by its own id, its
     * name as one safe line, the line of its grace ([deletedListLine]) and Restore in the quiet look
     * ([IphoneActions.restoreDeletedVault]), which acts on the vault the list holds for that id at the tap. The opening
     * press and Restore are enabled while nothing is busy, no ask of the page runs and no name field stands open; Restore
     * also only while this device may save, as on Android.
     */
    private fun deletedRows(form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        val free = actions.sharingCreateFree && actions.renameOpen == null
        val rows = ArrayList<IphoneRow>()
        val listed = actions.deletedVaults
        if (listed == null) {
            rows += form.press(DELETED_OPEN, IphoneSentences.placeholder(IphonePlaceholder.RECENTLY_DELETED), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.openDeletedVaults { run.done() }
            }
            actions.deletedVaultsSaid?.let { rows += IphoneRow.Line(DELETED_SAID, IphoneText.Plain(label(it)), IphoneLineLook.ERROR) }
            return rows
        }
        rows += form.press(DELETED_BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), null, IphonePressStyle.QUIET, actions.renameOpen == null, false, emptyList()) { _, run ->
            actions.closeDeletedVaults()
            run.done()
        }
        rows += IphoneRow.Title(DELETED_TITLE, IphoneSentences.placeholder(IphonePlaceholder.RECENTLY_DELETED), true, false)
        if (listed.isEmpty()) rows += IphoneRow.Line(DELETED_NONE, IphoneSentences.placeholder(IphonePlaceholder.RECENTLY_DELETED_NONE), IphoneLineLook.PLAIN)
        val restoreOn = free && actions.deletedVaultsRestoreOffered
        for (v in listed) {
            val vaultId = v.vaultId
            rows += IphoneRow.Line(deletedRowId(vaultId, NAME), IphoneText.Plain(label(v.name)), IphoneLineLook.PLAIN)
            deletedListLine(v)?.let { rows += IphoneRow.Line(deletedRowId(vaultId, DELETED_LINE), it, IphoneLineLook.QUIET) }
            rows += form.press(deletedRowId(vaultId, RESTORE), IphoneSentences.placeholder(IphonePlaceholder.VAULT_RESTORE), null, IphonePressStyle.QUIET, restoreOn, false, emptyList()) { _, run ->
                actions.restoreDeletedVault(vaultId) { run.done() }
            }
        }
        return rows
    }

    /**
     * A row of the recently deleted list, by Android's rule: nothing for a vault not marked deleted; the day its grace
     * ends only where the server served one; else the shared code's line that names no day.
     */
    private fun deletedListLine(v: DeletedVaultView): IphoneText? = when {
        !v.deleted -> null
        v.purgeAtMs > 0 -> IphoneText.ph(IphonePlaceholder.VAULT_DELETED_IN_GRACE, daySlot(v.purgeAtMs))
        else -> v.deletedNoDayLine?.let { line(it) }
    }

    /** The id of [vaultId]'s row of the recently deleted list that says [part], made from the vault's own id ([idPart]). */
    internal fun deletedRowId(vaultId: String, part: String): String = "$DELETED_LIST.${idPart(vaultId)}.$part"

    /**
     * The change that waits on [v] ([SharedVaultRow.waiting]), after its state lines, as Android draws it: which change it
     * is (the member by the name the change itself gives them, and the role), the engine's line, the being-sent line while
     * it is sent and the deletion's question while the row asks it, each plain; where the engine offers the acts on it
     * ([IphoneActions.waitingChangeActs]), Delete it now and Withdraw (Keep the vault for a deletion) in the quiet look,
     * each only where Android draws it ([deleteNowOffered], [withdrawOffered]), enabled while nothing is busy and no ask of
     * the page runs; then a move stopped on a frozen old vault with its close ([IphoneActions.closeFrozenMove]) and the
     * sender to confirm on this device ([IphoneActions.confirmVaultSender]), as Android's row answers them; and under
     * them what the last act on that vault's change or move said ([IphoneActions.waitingChangeSaid]), also once the
     * change is gone. The presses' ids carry the model's own number of the change object
     * ([IphoneActions.waitingChangeNumber]), so a press drawn for one change never acts on a newer one.
     */
    private fun waitingRows(form: IphoneForm, v: SharedVaultRow, actions: IphoneActions): List<IphoneRow> {
        val vaultId = v.vaultId
        val rows = ArrayList<IphoneRow>()
        fun add(part: String, text: IphoneText) {
            rows += IphoneRow.Line(vaultRowId(vaultId, part), text, IphoneLineLook.PLAIN)
        }
        val w = v.waiting
        if (w != null) {
            waitingKindLine(w)?.let { add(WAITING_KIND, it) }
            add(WAITING_LINE, line(w.line))
            w.sendingLine?.let { add(WAITING_SENDING, line(it)) }
            w.askLine?.let { add(WAITING_ASK, line(it)) }
            // The engine's acts are reached for only where the row would draw a press.
            if ((deleteNowOffered(w) || withdrawOffered(w)) && actions.waitingChangeActs) {
                val number = actions.waitingChangeNumber(w)
                val free = actions.sharingCreateFree
                if (deleteNowOffered(w)) {
                    rows += form.press(vaultRowId(vaultId, WAITING_DELETE_NOW) + "." + number, IphoneText.of(CopyKey.WAITING_DELETE_NOW), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                        actions.deleteWaitingNow(number) { run.done() }
                    }
                }
                val withdraw = w.withdrawLabel
                if (withdraw != null && withdrawOffered(w)) {
                    rows += form.press(vaultRowId(vaultId, WAITING_WITHDRAW) + "." + number, IphoneText.of(withdraw), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                        actions.withdrawWaiting(number) { run.done() }
                    }
                }
            }
        }
        // A move stopped on a frozen old vault, as Android draws it after the change: the engine's line, and where the
        // engine offers the act the quiet press that closes it, acting on the row that stands for this vault at the tap.
        v.frozenMoveClose?.let { closing ->
            add(FROZEN_MOVE, line(closing))
            if (actions.waitingChangeActs) {
                rows += form.press(vaultRowId(vaultId, FROZEN_MOVE_CLOSE), IphoneSentences.placeholder(IphonePlaceholder.MOVE_FROZEN_CLOSE_BUTTON), null, IphonePressStyle.QUIET, actions.sharingCreateFree, false, emptyList()) { _, run ->
                    actions.closeFrozenMove(vaultId) { run.done() }
                }
            }
        }
        // The sender to confirm on this device, in Android's second look; the press asks only while the row still names
        // the same person, whose id stays in the press and never in its row id.
        v.senderToConfirm?.let { sender ->
            val userId = sender.userId
            rows += form.press(vaultRowId(vaultId, CONFIRM_SENDER), IphoneText.of(CopyKey.CONFIRM_ON_THIS_DEVICE), null, IphonePressStyle.SECOND, actions.sharingCreateFree, false, emptyList()) { _, run ->
                actions.confirmVaultSender(vaultId, userId) { run.done() }
            }
        }
        actions.waitingChangeSaid(vaultId)?.let { said ->
            IphoneSentences.said(said)?.let {
                val look = if (said.result?.done == true) IphoneLineLook.PLAIN else IphoneLineLook.ERROR
                rows += IphoneRow.Line(vaultRowId(vaultId, WAITING_SAID), it, look)
            }
        }
        return rows
    }

    /** Which change waits, by Android's rule: the member it names and the role; null for a deletion and any other entry. */
    private fun waitingKindLine(w: WaitingChange): IphoneText? {
        val who = w.names?.let { personLine(it) } ?: return null
        return when (w.kind) {
            WaitingKind.ADD -> w.role?.let { IphoneText.ph(IphonePlaceholder.WAITING_KIND_ADD, who, roleWord(it)) }
            WaitingKind.REMOVE -> IphoneText.ph(IphonePlaceholder.WAITING_KIND_REMOVE, who)
            WaitingKind.ROLE -> w.role?.let { to ->
                w.roleBack?.let { IphoneText.ph(IphonePlaceholder.WAITING_KIND_ROLE, who, roleWord(it), roleWord(to)) }
                    ?: IphoneText.ph(IphonePlaceholder.WAITING_KIND_ROLE_TO, who, roleWord(to))
            }
            WaitingKind.OFFER -> IphoneText.ph(IphonePlaceholder.WAITING_KIND_OFFER, who)
            WaitingKind.DELETION, WaitingKind.OTHER -> null
        }
    }

    /**
     * The vault entry's second line: its role line ([roleLine]) and, on a line of its own under it, its owner where it has
     * one, in Android's words.
     */
    private fun secondLine(v: SharedVaultRow): String =
        listOfNotNull(roleLine(v), v.owner?.let { IphoneText.ph(IphonePlaceholder.VAULT_OWNER, personLine(it)).shown() }).joinToString("\n")

    /**
     * What a shared vault's row says under its entry, in Android's order and under Android's conditions (its owner is in
     * the entry's second line, [secondLine]): the line that its name comes once it is accepted, its history's state (in
     * the error look for a history that failed or a key that was refused), the history hint, the owner's lack of space
     * and whose space it is, its deletion, the copy this device keeps, the mark of a change that waits where no line of
     * that change is handed, the line of a vault read only here, an ownership offer, and a move out of it that is not
     * finished (in the error look).
     */
    private fun stateLines(v: SharedVaultRow): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        fun add(part: String, text: IphoneText, look: IphoneLineLook = IphoneLineLook.QUIET) {
            rows += IphoneRow.Line(vaultRowId(v.vaultId, part), text, look)
        }
        if (v.name == null && (v.log == VaultLogState.CONNECT_FIRST || v.log == VaultLogState.CONFIRM_FIRST || v.log == VaultLogState.LINK_AGAIN)) {
            add(NAME_ONCE_ACCEPTED, IphoneText.ph(IphonePlaceholder.VAULT_NAME_NOT_KNOWN))
        }
        logStateLine(v)?.let {
            add(LOG, it, if (v.log == VaultLogState.FAILED || v.log == VaultLogState.KEY_REFUSED) IphoneLineLook.ERROR else IphoneLineLook.PLAIN)
        }
        if (v.log == VaultLogState.LINK_AGAIN) add(LINK_AGAIN_DETAIL, IphoneText.Plain(IphoneApproved.LINK_AGAIN_DETAIL_NO_NAME))
        if (v.historyHint) add(HISTORY_HINT, IphoneText.of(CopyKey.VAULT_HISTORY_HINT))
        if (v.ownerOutOfSpace) {
            add(OUT_OF_SPACE, IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE))
            v.outOfSpaceLine?.let { add(OUT_OF_SPACE_WHOSE, line(it)) }
        }
        // A deleted vault: the day its grace ends only where the server served one, else the shared code's line with no day.
        when {
            !v.deleted -> Unit
            v.purgeAtMs > 0 -> add(DELETED, IphoneText.ph(IphonePlaceholder.VAULT_DELETED_IN_GRACE, daySlot(v.purgeAtMs)))
            else -> v.deletedNoDayLine?.let { add(DELETED, line(it)) }
        }
        // A copy kept for changes not sent anywhere else has no end date: Android names no day for it.
        if (v.heldUntilMs > 0 && !v.heldKeepsUnsaved) add(HELD_UNTIL, IphoneText.ph(IphonePlaceholder.VAULT_HELD_UNTIL, daySlot(v.heldUntilMs)))
        // The plain mark only where the shared code hands no line of the change that waits.
        if (v.changeWaiting && v.waiting == null) add(CHANGE_WAITING, IphoneText.Plain(IphoneApproved.VAULT_CHANGE_WAITING_MARK))
        v.readOnlyLine?.let { add(READ_ONLY, line(it), IphoneLineLook.PLAIN) }
        v.offer?.let { add(OFFER, offerLine(v, it)) }
        v.unfinishedMove?.let { add(UNFINISHED_MOVE, line(it), IphoneLineLook.ERROR) }
        return rows
    }

    /**
     * A history state's line: the row's own line where it carries more (the sender to connect with or to confirm, who
     * removed this account), else the state's sentence ([IphoneSentences.vaultLogState]).
     */
    internal fun logStateLine(v: SharedVaultRow): IphoneText? = when (v.log) {
        VaultLogState.VERIFIED -> null
        VaultLogState.CONNECT_FIRST -> v.connectFirstLine?.let { line(it) }
        VaultLogState.CONFIRM_FIRST -> IphoneText.approved(IphoneApproved.INCOMING_CONFIRM_FIRST, label(v.sharedBy?.serverName.orEmpty()))
        // Never named: a name beside keys andvari can no longer confirm is no one's word (INCOMING_LINK_AGAIN stays unused).
        VaultLogState.LINK_AGAIN -> IphoneSentences.vaultLogState(v.log)
        // A sender this build can't check yet: never named, no confirm press.
        VaultLogState.NEEDS_NEWER -> IphoneSentences.vaultLogState(v.log)
        VaultLogState.FROZEN -> IphoneText.Plain(IphoneApproved.VAULT_HISTORY_FORKED)
        VaultLogState.KEY_MISSING -> IphoneText.Plain(IphoneApproved.VAULT_KEY_MISSING)
        VaultLogState.REMOVED -> IphoneText.ph(if (v.removedByOwner) IphonePlaceholder.VAULT_REMOVED_BY_OWNER else IphonePlaceholder.VAULT_REMOVED_UNVERIFIED)
        else -> IphoneSentences.vaultLogState(v.log)
    }

    /**
     * The note of an open ownership offer, by who reads it: the person offered their own line; the owner who made it the
     * approved note naming the member, the vault and the day it ends; any other member the line naming the person offered.
     */
    private fun offerLine(v: SharedVaultRow, offer: OwnershipOfferRow): IphoneText = when {
        offer.toMe -> IphoneText.ph(IphonePlaceholder.VAULT_OFFER_TO_YOU)
        v.role == RoleInVault.OWNER -> IphoneText.approvedNamed(
            IphoneApproved.OWNERSHIP_OFFER_NOTE,
            NameSlot.said(personLine(offer.to)),
            NameSlot.of(v.name?.let { label(it) }, IphoneText.ph(IphonePlaceholder.VAULT_NAME_IN_LINE_NOT_KNOWN)),
            NameSlot.said(daySlot(offer.expiresAtMs)),
        )
        else -> IphoneText.ph(IphonePlaceholder.VAULT_OFFER, personLine(offer.to))
    }

    /** A person as Android names them: a contact's label, the server's word marked as such, or this account. */
    internal fun personLine(p: PersonName): String = when (p) {
        is PersonName.Contact -> label(p.label)
        is PersonName.Unverified -> CopyKey.MEMBER_UNVERIFIED.english + (p.serverName?.let { ": " + label(it) } ?: "")
        is PersonName.You -> IphoneText.ph(IphonePlaceholder.VAULT_YOU).shown()
    }

    /**
     * The vault's name; for a key that could not be opened the approved words in its place; any other row without a name
     * says, as its name, that this device does not know it.
     */
    internal fun vaultName(v: SharedVaultRow): IphoneText = v.name?.let { IphoneText.Plain(label(it)) }
        ?: if (v.log == VaultLogState.KEY_MISSING) IphoneText.Plain(IphoneApproved.VAULT_KEY_MISSING_TITLE) else IphoneText.ph(IphonePlaceholder.VAULT_NAME_NOT_KNOWN_TITLE)

    /** The row's second line: "shared vault", and the account's role in it where it has one, as Android words a role. */
    private fun roleLine(v: SharedVaultRow): String =
        listOfNotNull(IphoneText.ph(IphonePlaceholder.LIST_SHARED_VAULT).shown(), v.role?.let { roleWord(it) }).joinToString(PARTS)

    internal fun roleWord(role: RoleInVault): String = when (role) {
        RoleInVault.OWNER -> "owner"
        RoleInVault.WRITER -> "writer"
        RoleInVault.READER -> "reader"
    }

    /** A line of the shared code with every value shown as one safe line, as a name is. */
    internal fun line(l: CopyLine): IphoneText = IphoneText.of(CopyLine(l.key, l.values.map { label(it) }))

    private fun label(text: String): String = ItemText.label(text)

    /**
     * A vault's id as part of a row's id, as the import's page makes it: letters, digits and the dash as they are, every
     * other character as an underscore, its code in hex and an underscore, so two ids never give the same part.
     */
    internal fun idPart(id: String): String = buildString {
        for (c in id) {
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-') append(c) else append('_').append(c.code.toString(16)).append('_')
        }
    }
}
