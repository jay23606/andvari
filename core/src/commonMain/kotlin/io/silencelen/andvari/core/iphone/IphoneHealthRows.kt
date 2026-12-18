package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CheckRunView
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText

/** The parts of the Password health page, one on show at a time under its tabs: Passwords, Duplicates and Last checked. */
enum class IphoneHealthTab {
    PASSWORDS,
    DUPLICATES,
    CHECKED,
}

/**
 * The Password health page of the open vault, in Android's order: a way back that lets the content's view go
 * ([IphoneActions.closeHealth]) and its title; the view's message, where it has one, with a quiet Close
 * ([IphoneActions.dismissHealthMessage]); the engine's message of the page's last breach check that was not done, in the
 * error look ([IphoneActions.healthBreachesSaid]); the engine's offers after an answer of the run ([offerRows]); while a
 * check run is on, the login it stands on ([runRows]); the seven counts, one line each ([tiles], [tileText], [tileLook]);
 * the breach scan's progress while one runs; Check for breaches ([IphoneActions.checkBreaches]), enabled only while
 * nothing is busy, no scan runs and no check of the press waits for its answer; Check again
 * ([IphoneActions.refreshHealth]), enabled only while nothing is busy; the page's three tabs ([tabRows]); and under them
 * only the chosen part, with no title of its own, as Android draws its tabs: the logins with a password, in the view's
 * order, each one entry with its name as the vault's list shows it and its line ([passwordLine]) as its second line,
 * none a press; or the copies
 * ([duplicateRows]); or the logins by when they were last checked ([checkedRows]).
 */
internal object IphoneHealthRows {
    const val BACK = "vault.health.back"
    /** The page's tabs, a segmented choice ([IphoneRow.Pick.segments]); each tab is this, a full stop and its part. */
    const val TABS = "vault.health.tabs"
    const val TITLE = "vault.health.title"
    const val MESSAGE = "vault.health.message"
    const val MESSAGE_CLOSE = "vault.health.message.close"
    const val TILE = "vault.health.tile"
    const val REFRESH = "vault.health.refresh"
    const val SAID = "vault.health.said"
    const val SCAN = "vault.health.scan"
    const val CHECK_BREACHES = "vault.health.checkBreaches"
    const val LOGIN = "vault.health.password"
    const val DUPLICATE = "vault.health.duplicate"
    const val MARKED_TITLE = "vault.health.marked.title"
    const val MARKED = "vault.health.marked"
    const val CHECKED = "vault.health.checked"
    const val CHECKED_LINE = "vault.health.checked.line"
    const val SHOW_SNOOZED = "vault.health.checked.showSnoozed"
    const val ALL_SNOOZED = "vault.health.checked.allSnoozed"
    const val RUN_ALL = "vault.health.checked.runAll"
    const val RUN_NEVER = "vault.health.checked.runNever"
    const val RUN = "vault.health.run"
    const val OFFER_GONE_LINE = "vault.health.offer.gone.line"
    const val OFFER_GONE_KEEP = "vault.health.offer.gone.keep"
    const val OFFER_GONE_TRASH = "vault.health.offer.gone.trash"
    const val OFFER_BAD_LINE = "vault.health.offer.bad.line"
    const val OFFER_BAD_LATER = "vault.health.offer.bad.later"
    const val OFFER_BAD_OPEN = "vault.health.offer.bad.open"
    const val OFFER_BAD_NEW = "vault.health.offer.bad.new"

    /**
     * The four answers of the check run, in Android's order: each with the code the content takes (it worked, it refused
     * the password, gone, could not finish) and its own line. Code and line stand in one entry, so no code is drawn
     * without its words and no other code can be drawn at all.
     */
    private enum class Verdict(val code: String, val line: IphonePlaceholder) {
        OK("ok", IphonePlaceholder.HEALTH_VERDICT_OK),
        BAD("bad", IphonePlaceholder.HEALTH_VERDICT_BAD),
        GONE("gone", IphonePlaceholder.HEALTH_VERDICT_GONE),
        BLOCKED("blocked", IphonePlaceholder.HEALTH_VERDICT_BLOCKED),
    }

    /** The codes of the four answers ([Verdict]), in their order. */
    internal val VERDICTS: List<String> = Verdict.entries.map { it.code }

    /** What stands between the Breached count and what qualifies it, as Android's card says it. */
    private const val HINT_PARTS = " · "

    /** What stands between the parts of a login's line, as Android's Passwords tab joins them. */
    private const val MARK_PARTS = "  ·  "

    /**
     * One of the seven counts: its label, its value as the line says it, its tone, what qualifies it, and its value as
     * its tile shows it ([tileValue], which differs only for a breached count not known yet).
     */
    internal class Tile(val label: IphonePlaceholder, val value: String, val tone: IphoneTileTone, val hint: String?, val tileValue: String = value)

    /** What a count's tile shows while the count is not known yet: an em dash, which reads as "not yet" and not as a fault. */
    private const val NOT_KNOWN = "—"

    fun rows(form: IphoneForm, state: ContentState, h: HealthView, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeHealth() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH), false, false)
        h.message?.let {
            rows += IphoneRow.Line(MESSAGE, IphoneText.Plain(it), IphoneLineLook.PLAIN)
            rows += form.press(MESSAGE_CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.dismissHealthMessage()
                run.done()
            }
        }
        actions.healthBreachesSaid?.let { rows += IphoneRow.Line(SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        val free = !s.busy && !state.busy
        val writable = free && IphoneVaultRows.canAdd(state) && !actions.healthBreachesRuns
        rows += offerRows(form, h, writable, actions)
        h.run?.let { rows += runRows(form, it, free, writable, actions) }
        tiles(h.tiles).forEachIndexed { n, t ->
            val tile = IphoneTile(t.tileValue, IphoneSentences.placeholder(t.label), t.tone, t.hint)
            rows += IphoneRow.Line("$TILE.$n", IphoneText.Plain(tileText(t)), tileLook(t.tone), tile)
        }
        h.scan?.let { rows += IphoneRow.Line(SCAN, IphoneText.ph(IphonePlaceholder.HEALTH_CHECKING, it.done.toString(), it.total.toString()), IphoneLineLook.PLAIN) }
        val checkable = free && h.scan == null && !actions.healthBreachesRuns
        // The page's one main press; Check again under it is a quiet row that acts where it stands.
        rows += form.press(CHECK_BREACHES, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_CHECK_BREACHES), null, IphonePressStyle.MAIN, checkable, false, emptyList()) { _, run ->
            actions.checkBreaches { run.done() }
        }
        rows += form.press(REFRESH, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_REFRESH), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.refreshHealth()
            run.done()
        }
        val tab = actions.healthTab
        rows += tabRows(form, tab, actions)
        when (tab) {
            IphoneHealthTab.PASSWORDS -> {
                // Each login is one entry of a row of its own that only says what it says: its name, and its line as
                // its second line.
                for (p in h.passwords) {
                    val at = "$LOGIN.${p.itemId}"
                    rows += form.many(at, listOf(form.shownEntry(at, p.itemId, IphoneText.Plain(ItemText.label(p.name)), IphoneText.Plain(passwordLine(p)))))
                }
            }
            IphoneHealthTab.DUPLICATES -> rows += duplicateRows(form, h, writable, actions)
            IphoneHealthTab.CHECKED -> rows += checkedRows(form, h, writable, actions)
        }
        return rows
    }

    /**
     * The page's tabs, as Android's Password health has them: Passwords, Duplicates and Last checked, in that order, the
     * three segments of one segmented choice ([TABS]), the part on show ([IphoneActions.healthTab]) chosen. A tab shows
     * its part ([IphoneActions.chooseHealthTab]) and asks the engine nothing, so the tabs are enabled while something is
     * busy too. Only the chosen part is drawn under them.
     */
    private fun tabRows(form: IphoneForm, tab: IphoneHealthTab, actions: IphoneActions): List<IphoneRow> =
        listOf(
            Triple(IphoneHealthTab.PASSWORDS, "passwords", IphonePlaceholder.HEALTH_TAB_PASSWORDS),
            Triple(IphoneHealthTab.DUPLICATES, "duplicates", IphonePlaceholder.HEALTH_TAB_DUPLICATES),
            Triple(IphoneHealthTab.CHECKED, "checked", IphonePlaceholder.HEALTH_TAB_STALENESS),
        ).map { (each, part, words) ->
            form.choice("$TABS.$part", IphoneSentences.placeholder(words), null, each == tab, true, segments = TABS) { actions.chooseHealthTab(each) }
        }

    /**
     * The copies, as Android's Duplicates tab draws them: each group in the view's order, with its sites,
     * each member's line with the engine's refusal or Keep this one, the group's merge refusal, then Merge (where the
     * engine does not refuse it) and Not duplicates; then the groups marked as not duplicates, each with Put back. Keep
     * this one and Merge open their question in place ([IphoneActions.askKeepDuplicate], [IphoneActions.askMergeDuplicates]):
     * the engine's sentence, a Back and the same press again, which alone acts, under an id of that question's own. Every
     * press but a question's Back is enabled only while [writable].
     */
    private fun duplicateRows(form: IphoneForm, h: HealthView, writable: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val asked = actions.healthDuplicateAsked as? IphoneTrustModel.DuplicateQuestion
        for (d in h.duplicates) {
            val group = "$DUPLICATE.${d.signature}"
            rows += IphoneRow.Line(group, IphoneText.ph(IphonePlaceholder.HEALTH_DUPLICATES, d.sites), IphoneLineLook.PLAIN)
            for (mbr in d.members) {
                val member = "$group.member.${mbr.itemId}"
                rows += IphoneRow.Line(member, IphoneText.Plain(listOf(mbr.name, mbr.username, mbr.vaultName).joinToString(MARK_PARTS) { ItemText.label(it) }), IphoneLineLook.PLAIN)
                val refusal = mbr.keepRefusal
                if (refusal != null) {
                    rows += IphoneRow.Line("$member.refusal", IphoneText.Plain(refusal), IphoneLineLook.QUIET)
                    continue
                }
                val q = asked?.takeIf { it.signature == d.signature && it.itemId == mbr.itemId }
                if (q != null) {
                    rows += question(form, member, mbr.keepConfirm, "$member.keep.${q.number}", IphonePlaceholder.HEALTH_KEEP_THIS, q, writable, actions)
                } else {
                    rows += quiet(form, "$member.keep", IphonePlaceholder.HEALTH_KEEP_THIS, writable) { actions.askKeepDuplicate(d.signature, mbr.itemId) }
                }
            }
            d.mergeRefusal?.let { rows += IphoneRow.Line("$group.mergeRefusal", IphoneText.Plain(it), IphoneLineLook.QUIET) }
            val q = asked?.takeIf { it.signature == d.signature && it.itemId == null }
            if (q != null) {
                rows += question(form, group, d.mergeConfirm, "$group.merge.${q.number}", IphonePlaceholder.HEALTH_MERGE, q, writable, actions)
            } else {
                if (d.mergeRefusal == null) rows += quiet(form, "$group.merge", IphonePlaceholder.HEALTH_MERGE, writable) { actions.askMergeDuplicates(d.signature) }
                rows += form.press("$group.notDuplicates", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_NOT_DUPLICATES), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                    actions.markNotDuplicates(d.signature) { run.done() }
                }
            }
        }
        if (h.notDuplicates.isNotEmpty()) {
            rows += IphoneRow.Line(MARKED_TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_MARKED_NOT_DUPLICATES), IphoneLineLook.PLAIN)
            for (d in h.notDuplicates) {
                val marked = "$MARKED.${d.signature}"
                rows += IphoneRow.Line(marked, IphoneText.Plain(ItemText.label(d.sites) + MARK_PARTS + d.members.joinToString(", ") { ItemText.label(it.name) }), IphoneLineLook.PLAIN)
                rows += form.press("$marked.putBack", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_PUT_BACK), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                    actions.restoreDuplicates(d.signature) { run.done() }
                }
            }
        }
        return rows
    }

    /**
     * The logins by when they were last checked, as Android's Last checked tab draws them: their line; the
     * choice to list the snoozed logins too, whose mark is the view's and whose press asks the opposite of it
     * ([IphoneActions.setHealthShowSnoozed]); the line that every login is snoozed, where the view says so; while no run is
     * on and a login is listed, Check every login and, where one was never checked, Check only those never checked
     * ([IphoneActions.startCheckRun]); then each login in the view's order: its name and username ([nameLine]), its state
     * (in the error look where its last check failed), its dates where it has any, Check this login
     * ([IphoneActions.checkLogin]) while no run is on, and Stop snoozing ([IphoneActions.unsnoozeLogin]) where it is
     * snoozed. Every press but the choice is enabled only while [writable].
     */
    private fun checkedRows(form: IphoneForm, h: HealthView, writable: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(CHECKED_LINE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_STALENESS), IphoneLineLook.PLAIN)
        val show = h.showSnoozed
        rows += form.onOff(SHOW_SNOOZED, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_SHOW_SNOOZED), show, true) { actions.setHealthShowSnoozed(!show) }
        if (h.allSnoozed) rows += IphoneRow.Line(ALL_SNOOZED, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_ALL_SNOOZED), IphoneLineLook.PLAIN)
        if (h.run == null && h.staleness.isNotEmpty()) {
            rows += quiet(form,RUN_ALL, IphonePlaceholder.HEALTH_RUN_ALL, writable) { actions.startCheckRun(false) }
            if (h.staleness.any { it.neverChecked }) {
                rows += quiet(form,RUN_NEVER, IphonePlaceholder.HEALTH_RUN_NEVER_CHECKED, writable) { actions.startCheckRun(true) }
            }
        }
        for (s in h.staleness) {
            val login = "$CHECKED.${s.itemId}"
            rows += IphoneRow.Line(login, IphoneText.Plain(nameLine(s.name, s.username)), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line("$login.state", IphoneText.Plain(s.state), if (s.failing) IphoneLineLook.ERROR else IphoneLineLook.QUIET)
            if (s.dates.isNotEmpty()) rows += IphoneRow.Line("$login.dates", IphoneText.Plain(s.dates), IphoneLineLook.QUIET)
            if (h.run == null) {
                val itemId = s.itemId
                rows += quiet(form,"$login.check", IphonePlaceholder.HEALTH_CHECK_THIS, writable) { actions.checkLogin(itemId) }
            }
            if (s.snoozed) {
                val itemId = s.itemId
                rows += form.press("$login.unsnooze", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_UNSNOOZE), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                    actions.unsnoozeLogin(itemId) { run.done() }
                }
            }
        }
        return rows
    }

    /**
     * The check run on the login [r] it stands on, as Android's panel draws it: its place in the run, its name and
     * username ([nameLine]), its site as one safe line where it has one, and under it, as the iPhone's rule for an
     * opened address says ([IphoneSiteOpening]), the line that it is not opened, or a quiet press that hands Swift the
     * address to open, always enabled, made at the tap only from the run's login on show at this position
     * ([IphoneActions.healthSiteToOpen]) and handed out only while it is the address the press was drawn for, or nothing; where it has a password the copy of it by the item page's road for a stored secret ([IphoneItemRows.askedClipRows],
     * asked through the ask only, by [IphoneActions.healthPasswordToCopy], and handed over as a clip), the four answers in Android's order ([VERDICTS]), each enabled only while
     * [writable], then Skip and Stop, always enabled. Every id holds the run's position and the login's id, and each
     * press carries the login it was drawn for, so a press kept from the login before asks nothing of the next.
     */
    private fun runRows(form: IphoneForm, r: CheckRunView, free: Boolean, writable: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val itemId = r.itemId
        val position = r.position
        val at = "$RUN.$position.$itemId"
        rows += IphoneRow.Line("$at.position", IphoneText.ph(IphonePlaceholder.HEALTH_RUN_POSITION, position.toString(), r.total.toString()), IphoneLineLook.QUIET)
        rows += IphoneRow.Line("$at.name", IphoneText.Plain(nameLine(r.name, r.username)), IphoneLineLook.PLAIN)
        val site = r.site
        if (site != null) {
            rows += IphoneRow.Line("$at.site", IphoneText.Plain(ItemText.label(site)), IphoneLineLook.QUIET)
            when (val opening = IphoneSiteOpening.of(site)) {
                IphoneSiteOpen.Refused -> {
                    rows += IphoneRow.Line("$at.site.refused", IphoneSentences.placeholder(IphonePlaceholder.OPEN_SITE_REFUSED), IphoneLineLook.QUIET)
                }
                is IphoneSiteOpen.Address -> {
                    val drawn = opening.address
                    rows += form.addressPress("$at.site.open", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_OPEN_SITE), null, IphonePressStyle.QUIET, true) {
                        actions.healthSiteToOpen(itemId, position)?.takeIf { it == drawn }
                    }
                }
                IphoneSiteOpen.None -> {}
            }
        }
        if (r.hasPassword) {
            val mark = "$at.copy"
            val sign = (actions.healthCopied as? IphoneTrustModel.HealthCopySign)?.takeIf { it.mark == mark }
            // The time is read after the tap's text: the copy that gave it set its sign with the time of now.
            val clearMs = { (actions.healthCopied as? IphoneTrustModel.HealthCopySign)?.takeIf { it.mark == mark }?.clearMs ?: sign?.clearMs ?: 0L }
            rows += IphoneItemRows.askedClipRows(form, mark, "$mark.said", sign != null, !free, clearMs) { given ->
                actions.healthPasswordToCopy(itemId, position, mark, given)
            }
        }
        for (verdict in Verdict.entries) {
            val result = verdict.code
            rows += form.press("$at.answer.$result", IphoneSentences.placeholder(verdict.line), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                actions.recordCheck(itemId, position, result) { run.done() }
            }
        }
        rows += quiet(form,"$at.skip", IphonePlaceholder.HEALTH_SKIP, true) { actions.skipCheck() }
        rows += quiet(form,"$at.stop", IphonePlaceholder.HEALTH_STOP, true) { actions.stopCheckRun() }
        return rows
    }

    /**
     * The engine's two offers after an answer of the check run, as Android's panel draws them: for a login marked as gone
     * its line with the name as one safe line, Keep it ([IphoneActions.keepGoneLogin]) and Move to trash
     * ([IphoneActions.trashGoneLogin]); for a login marked as refusing its password its line, Later
     * ([IphoneActions.declineBadOffer]), Open the item ([IphoneActions.openBadOffer]) and Make a new password
     * ([IphoneActions.makeBadOfferPassword]). Move to trash and Make a new password are enabled only while [writable],
     * the others while no action of the page waits for its answer, as [writable] holds too. Each press carries the login of the offer it was drawn for, and its id holds that login's id, since the
     * form acts a tap as the press of the same id drawn at the tap: a press kept from an earlier offer asks nothing of
     * the next.
     */
    private fun offerRows(form: IphoneForm, h: HealthView, writable: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // No action of the page waits for its answer: while one does, these presses ask nothing.
        val idle = !actions.healthBreachesRuns
        h.offerDelete?.let { o ->
            val itemId = o.itemId
            rows += IphoneRow.Line(OFFER_GONE_LINE, IphoneText.ph(IphonePlaceholder.HEALTH_OFFER_GONE, ItemText.label(o.name)), IphoneLineLook.PLAIN)
            rows += form.press("$OFFER_GONE_KEEP.$itemId", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_KEEP_IT), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                actions.keepGoneLogin(itemId) { run.done() }
            }
            rows += form.press("$OFFER_GONE_TRASH.$itemId", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_TO_TRASH), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                actions.trashGoneLogin(itemId) { run.done() }
            }
        }
        h.offerBad?.let { o ->
            val itemId = o.itemId
            rows += IphoneRow.Line(OFFER_BAD_LINE, IphoneText.ph(IphonePlaceholder.HEALTH_OFFER_BAD, ItemText.label(o.name)), IphoneLineLook.PLAIN)
            rows += form.press("$OFFER_BAD_LATER.$itemId", IphoneSentences.placeholder(IphonePlaceholder.LATER), null, IphonePressStyle.QUIET, idle, false, emptyList()) { _, run ->
                actions.declineBadOffer(itemId) { run.done() }
            }
            rows += quiet(form, "$OFFER_BAD_OPEN.$itemId", IphonePlaceholder.HEALTH_OPEN_ITEM, idle) { actions.openBadOffer(itemId) }
            rows += quiet(form, "$OFFER_BAD_NEW.$itemId", IphonePlaceholder.HEALTH_NEW_PASSWORD, writable) { actions.makeBadOfferPassword(itemId) }
        }
        return rows
    }

    /** A login's name and, where it has one, its username, each as one safe line, joined as Android's Health rows join them. */
    internal fun nameLine(name: String, username: String): String =
        ItemText.label(name) + (if (username.isEmpty()) "" else MARK_PARTS + ItemText.label(username))

    /** A quiet press that does [open] once: it opens a question, or asks one plain call of the content. */
    private fun quiet(form: IphoneForm, id: String, label: IphonePlaceholder, enabled: Boolean, open: () -> Unit): IphoneRow.Press =
        form.press(id, IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            open()
            run.done()
        }

    /** An open question under [at]: the engine's sentence where it gives one, Back, and the second press [yes], which alone acts. */
    private fun question(
        form: IphoneForm,
        at: String,
        sentence: String?,
        yes: String,
        label: IphonePlaceholder,
        q: IphoneTrustModel.DuplicateQuestion,
        writable: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val confirm = if (q.itemId == null) "$at.mergeConfirm" else "$at.confirm"
        sentence?.let { rows += IphoneRow.Line(confirm, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        rows += quiet(form, "$at.back", IphonePlaceholder.ITEM_BACK, true) { actions.closeDuplicateQuestion() }
        rows += form.press(yes, IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
            actions.confirmDuplicateQuestion(q) { run.done() }
        }
        return rows
    }

    /**
     * A login's line under its name, as Android's Passwords tab builds it: the engine's strength, then how many other
     * logins have this password where that is more than nought, then its breaches where they are known and more than
     * nought, joined with Android's separator.
     */
    internal fun passwordLine(p: HealthPasswordView): String = listOfNotNull(
        p.strength,
        counted(p.reused.toLong(), IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE).shown().takeIf { p.reused > 0 },
        p.breaches?.takeIf { it > 0 }?.let { counted(it, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE).shown() },
    ).joinToString(MARK_PARTS)

    /**
     * The seven counts in Android's order. The logins are neutral at any count. Weak, reused, duplicates and not working
     * are bad above nought and good at nought. The breached count is bad above nought and good at nought, neutral at
     * nought while the view qualifies it ([HealthTilesView.breachedHint]), and unknown while it is not known (its line
     * says a question mark, its tile an em dash). Not checked is unknown above nought, since a login not yet checked is
     * not at fault, and good at nought.
     */
    internal fun tiles(t: HealthTilesView): List<Tile> {
        fun judged(v: Int) = if (v > 0) IphoneTileTone.BAD else IphoneTileTone.GOOD
        fun n(label: IphonePlaceholder, v: Int, tone: IphoneTileTone = judged(v)) = Tile(label, v.toString(), tone, null)
        val breached = t.breached
        return listOf(
            n(IphonePlaceholder.HEALTH_TILE_LOGINS, t.logins, IphoneTileTone.NEUTRAL),
            n(IphonePlaceholder.HEALTH_TILE_WEAK, t.weak),
            n(IphonePlaceholder.HEALTH_TILE_REUSED, t.reused),
            Tile(
                IphonePlaceholder.HEALTH_TILE_BREACHED, breached?.toString() ?: "?",
                when {
                    breached == null -> IphoneTileTone.UNKNOWN
                    breached > 0 -> IphoneTileTone.BAD
                    t.breachedHint != null -> IphoneTileTone.NEUTRAL
                    else -> IphoneTileTone.GOOD
                },
                t.breachedHint,
                breached?.toString() ?: NOT_KNOWN,
            ),
            n(IphonePlaceholder.HEALTH_TILE_DUPLICATES, t.duplicates),
            n(IphonePlaceholder.HEALTH_TILE_UNCHECKED, t.unchecked, if (t.unchecked > 0) IphoneTileTone.UNKNOWN else IphoneTileTone.GOOD),
            n(IphonePlaceholder.HEALTH_TILE_FAILING, t.failing),
        )
    }

    /** A count's one line, as Android's card says it to a screen reader: its label, a colon, its value, and what qualifies it. */
    internal fun tileText(t: Tile): String =
        IphoneSentences.placeholder(t.label).shown() + ": " + t.value + (t.hint?.let { HINT_PARTS + it } ?: "")

    /** The look of a count's line by its tone: bad in the error look, good plain, neutral and unknown (no verdict) quiet. */
    internal fun tileLook(tone: IphoneTileTone): IphoneLineLook = when (tone) {
        IphoneTileTone.BAD -> IphoneLineLook.ERROR
        IphoneTileTone.GOOD -> IphoneLineLook.PLAIN
        IphoneTileTone.NEUTRAL, IphoneTileTone.UNKNOWN -> IphoneLineLook.QUIET
    }
}
