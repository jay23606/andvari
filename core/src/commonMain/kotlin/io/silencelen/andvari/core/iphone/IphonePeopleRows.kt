package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The page of the account's people: the engine's contacts ([io.silencelen.andvari.core.app.AccountSnapshot.contacts])
 * while no vault's members stand, opened from the Sharing page ([IphoneSharingRows.PEOPLE_OPEN]) and drawn in its place,
 * as Android draws its section of people. The title; then per person, in the screen's order and once per person, one
 * entry ([IphoneForm.menuEntry]) of their line (codes compared or not, their label as one safe line), with the approved
 * chip as its mark and the approved detail as its second line where they stand, and its menu: Confirm on this device
 * where they are not used here, Compare codes where the comparison can be opened and the codes were not compared, and
 * Remove this person, marked destructive, which asks no question first, as on Android: the dialog of the person's menu,
 * titled with the person, is its step; then, where the screen says the people were not reviewed, the approved notice
 * and its press; last, Close, which brings the Sharing page back. A person's rows carry the person's own id made safe for
 * a row id ([IphoneSharingRows.idPart]), never a place; with nobody to draw, the empty diamond ([IphoneMarkVariant.EMPTY])
 * and under it one quiet line right under the title say so and how someone gets there, and a press acts only for that person as the screen lists them at
 * the tap; Compare codes carries the number the Sharing page gives it ([IphoneSharingRows.compareRowId]) and opens that
 * comparison as the Sharing page's press does ([IphoneSharingRows.comparePress]). Every press is
 * enabled while nothing is busy and no ask of the page runs ([IphoneActions.peopleFree]); Compare codes also only while no
 * warning before a share stands.
 */
internal object IphonePeopleRows {
    const val ROOT = "vault.people"
    const val TITLE = "$ROOT.title"
    private const val PERSON = "$ROOT.person"
    const val LINE = "line"
    const val CONFIRM = "confirm"
    const val REMOVE = "remove"
    const val EMPTY = "$ROOT.empty"
    const val NOT_REVIEWED = "$ROOT.notReviewed"
    const val REVIEW = "$ROOT.review"
    const val CLOSE = "$ROOT.close"

    /** The id of the row of the person [userId] that says [part]. */
    internal fun personRowId(userId: String, part: String): String = "$PERSON.${IphoneSharingRows.idPart(userId)}.$part"

    /**
     * The page is drawn: the vault is open on an account (the place and the snapshot unlocked, no entry screen), the
     * contacts stand with no vault's members, none of the account's other screens that hide the vault's pages stands, and
     * the Sharing page this page stands over is still held for the content on show ([IphoneTrustModel.sharingOnShow]).
     */
    fun shows(place: Place, snapshot: AppSnapshot, model: IphoneTrustModel): Boolean {
        if (place.phase != AppPhase.UNLOCKED || snapshot.phase != AppPhase.UNLOCKED || place.screen != null) return false
        val a = snapshot.account ?: return false
        return a.contacts != null && a.members == null && a.kit == null && a.opened == null && a.comparing == null &&
            a.links == null && a.moving == null && a.deviceLink == null && model.sharingOnShow()
    }

    fun page(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) {
            // The key is the vault list's: the page names itself.
            form.page("people")
            frame(rows(form, now(), actions))
        }

    private fun rows(form: IphoneForm, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val account = s.account ?: return emptyList()
        val screen = account.contacts ?: return emptyList()
        val free = actions.peopleFree
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.PEOPLE), false, false)
        val seen = HashSet<String>()
        for (c in screen.contacts) {
            if (!seen.add(c.userId)) continue
            val userId = c.userId
            // One entry of the person: their line, the chip beside it as its mark, what it means under it as its second
            // line, and their presses as its menu.
            val at = personRowId(userId, LINE)
            val entry = IphoneSharingRows.idPart(userId)
            val menu = ArrayList<IphoneRow.Press>()
            if (offersConfirm(c)) {
                menu += form.menuPress(at, entry, personRowId(userId, CONFIRM), IphoneText.of(CopyKey.CONFIRM_ON_THIS_DEVICE), false, free, emptyList()) { _, run ->
                    actions.confirmOnThisDevice(userId) { run.done() }
                }
            }
            if (c.canCompare && !c.compared) {
                val number = actions.compareNumber(c)
                menu += form.menuPress(at, entry, IphoneSharingRows.compareRowId(number), IphoneText.of(CopyKey.COMPARE_CODES), false, free && account.shareWarning == null, emptyList()) { _, run ->
                    actions.openCompare(number) { run.done() }
                }
            }
            menu += form.menuPress(at, entry, personRowId(userId, REMOVE), IphoneSentences.placeholder(IphonePlaceholder.CONTACT_REMOVE), true, free, emptyList()) { _, run ->
                actions.removeContact(userId) { run.done() }
            }
            rows += form.many(at, listOf(form.menuEntry(at, entry, contactLine(c), detail(c), mark = chip(c), menu = menu)))
        }
        // Nobody drew: the empty diamond and the one quiet line stand right under the title, before the notice and Close.
        if (seen.isEmpty()) {
            rows.add(1, IphoneRow.Mark("$EMPTY.mark", IphoneMarkVariant.EMPTY))
            rows.add(2, IphoneRow.Line(EMPTY, IphoneSentences.placeholder(IphonePlaceholder.PEOPLE_EMPTY), IphoneLineLook.QUIET))
        }
        if (screen.peopleNotReviewed) {
            rows += IphoneRow.Line(NOT_REVIEWED, IphoneText.Plain(IphoneApproved.PEOPLE_NOT_REVIEWED), IphoneLineLook.PLAIN)
            rows += form.press(REVIEW, IphoneText.Plain(IphoneApproved.PEOPLE_REVIEW_THE_LIST), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.reviewPeople()
                run.done()
            }
        }
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.closePeople()
            run.done()
        }
        return rows
    }

    /** A person's line, as Android words it: their codes compared or not yet, their label as one safe line. */
    internal fun contactLine(c: ContactRow): IphoneText =
        IphoneText.ph(if (c.compared) IphonePlaceholder.CONTACT_COMPARED else IphonePlaceholder.CONTACT_NOT_COMPARED, ItemText.label(c.label))

    /** Beside a contact no tap can make current here: how they stand (approved chip); null for any other contact. */
    internal fun chip(c: ContactRow): IphoneText? = when (c.use) {
        io.silencelen.andvari.core.client.link.ContactUse.NEEDS_NEWER -> IphoneText.Plain(io.silencelen.andvari.core.client.link.ContactWords.NEEDS_NEWER)
        io.silencelen.andvari.core.client.link.ContactUse.LINK_AGAIN -> IphoneText.Plain(io.silencelen.andvari.core.client.link.ContactWords.LINK_AGAIN)
        else -> null
    }

    /** Under such a contact: what it means and what to do (approved detail); null for any other contact. */
    internal fun detail(c: ContactRow): IphoneText? = when (c.use) {
        io.silencelen.andvari.core.client.link.ContactUse.NEEDS_NEWER -> IphoneText.Plain(io.silencelen.andvari.core.client.link.ContactWords.NEEDS_NEWER_DETAIL)
        io.silencelen.andvari.core.client.link.ContactUse.LINK_AGAIN ->
            IphoneText.Plain(io.silencelen.andvari.core.client.link.ContactWords.LINK_AGAIN_DETAIL.replace("{0}", c.label))
        else -> null
    }

    /** The confirm press only where a tap can make the contact current. */
    internal fun offersConfirm(c: ContactRow): Boolean =
        !c.currentHere && c.use != io.silencelen.andvari.core.client.link.ContactUse.NEEDS_NEWER &&
            c.use != io.silencelen.andvari.core.client.link.ContactUse.LINK_AGAIN
}
