package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.SignInAnswer

/**
 * The rows that stand above every screen, in front of the screen's own rows, in the order the phone stacks them: the
 * first notice of old data that could not be deleted, the update notice, a contained fault with its close, the notice of
 * a wiped kit, the notice that the server's policy removed this device's copy, then what was said on the screen on show
 * and, under it, what can be done about it ([waysOut]). Built inside the list's
 * build, so that a tap acts on the frame as it stands at that moment.
 */
internal object IphoneFrameRows {
    /**
     * [own], the screen's own rows, with the frame's rows of the snapshot [now] gives in front; last of them, while it is
     * open, the question for the name ([IphoneNameAskRows]), over whatever screen stands, and while the engine asks before
     * a secret is shown or copied, its sheet ([IphoneAskAgainRows.panel]), over whichever page of the open vault stands.
     */
    fun inFront(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions, own: List<IphoneRow>): List<IphoneRow> {
        val s = now()
        val frame = buildList {
            // Old data an earlier version left that could not be deleted: told once, first, above every screen.
            addAll(oldDataNotice(form, now, s, actions))
            // A notice above the screen that stays usable, never a wall.
            if (model.updateNoticeOn(s)) {
                add(IphoneRow.Line("frame.update", IphoneSentences.placeholder(IphonePlaceholder.UPDATE_REQUIRED), IphoneLineLook.ERROR))
            }
            val fault = model.wentWrong.value
            if (fault != null) {
                add(IphoneRow.Line("frame.wentWrong", IphoneSentences.wentWrong(fault), IphoneLineLook.ERROR))
                add(dismissFault(form, model, now, fault))
            }
            // A recovery kit that was on show was wiped: said above whatever is on show, in every phase, until dismissed.
            addAll(kitWiped(form, model, s))
            // The server's policy removed this device's copy: said above whatever is on show, in every phase, until dismissed.
            addAll(policyWipe(form, model, s))
            // An answer a part of the screen shows in place is not repeated here, nor a line the fault above already says.
            val said = shownSaid(model, s, fault)
            val text = said?.let { IphoneSentences.said(it) }
            if (text != null) add(IphoneRow.Line("frame.said", text, IphoneLineLook.ERROR))
            addAll(waysOut(form, s, said?.result?.takeIf { text != null }, actions))
            IphoneNameAskRows.ask(form, model.nameAsk.value, s, actions)?.let { add(it) }
            // The ask before a secret is shown or copied, over whichever page of the open vault stands.
            IphoneAskAgainRows.panel(form, model, s)?.let { add(it) }
        }
        return frame + own
    }

    /**
     * What the person can do about the answer [result] said above, drawn under its line as the phone's other app draws it
     * under the same answer, in its order: for keys this phone does not know, the line that says what can be done; the way
     * out the answer names ([KeptStops.wayOut], drawn by [IphoneAskRows.wayOut], which keeps it off while the kit is on show
     * and where nothing kept stands in the way); then, wherever [s] hands one, the offer to forget an earlier account
     * ([IphoneAskRows.earlierAccount], only in the entry phase). The ended device link draws its own way out and offer
     * under its line, and the operator's help its stop's own way out and keys line, so the frame adds none of those there.
     *
     * The way out's ids hold the answer and a mark of the kept account, and the offer's ids its step, so that a press kept
     * from an earlier drawing finds no row of its id once the answer, the kept account or the step has changed.
     */
    private fun waysOut(form: IphoneForm, s: AppSnapshot, result: IntentResult?, actions: IphoneActions): List<IphoneRow> {
        val entry = s.entry
        if (entry is EntryScreen.LinkDeviceEnded) return emptyList()
        val rows = ArrayList<IphoneRow>()
        if (result != null && entry !is EntryScreen.OperatorHelp) {
            if (result == SignInAnswer.SERVER_KEYS_NOT_KNOWN_HERE) {
                rows += IphoneRow.Line("frame.keysWayOut", IphoneSentences.placeholder(IphonePlaceholder.SIGN_IN_KEYS_WAY_OUT), IphoneLineLook.PLAIN)
            }
            rows += IphoneAskRows.wayOut(KeptStops.wayOut(result), s, "frame.wayOut." + resultMark(result) + "." + keptMark(s), form, actions)
        }
        s.earlierAccount?.let { offer ->
            val step = if (offer.confirming && offer.confirmTitle != null && offer.confirmLabel != null) "second" else "first"
            rows += IphoneAskRows.earlierAccount(offer, s, "frame.earlier.$step", form, actions)
        }
        return rows
    }

    /** What the frame says on the screen of [s]: not an answer a part of the screen shows in place, nor the [fault]'s own line. */
    private fun shownSaid(model: IphoneTrustModel, s: AppSnapshot, fault: WentWrong?): Said? =
        model.saidOn(s)?.takeIf { it.section == null && !(fault != null && it.words.own == fault.line) }

    /**
     * The answer whose line the frame draws on the screen of [s], and under which it draws that answer's way out; null
     * where it draws none. The first screen reads it so that the way out a wiped kit's notice names is not drawn a second
     * time beside the same way out under this line.
     */
    internal fun saidResult(model: IphoneTrustModel, s: AppSnapshot): IntentResult? {
        val said = shownSaid(model, s, model.wentWrong.value) ?: return null
        return said.result?.takeIf { IphoneSentences.said(said) != null }
    }

    /**
     * The notice that a recovery kit on show was wiped ([AppSnapshot.kitWiped]), as the phone's other app draws it: the
     * account the kit was for, as text only; the shared code's lines in its order, the first in the look of a warning
     * (that the kit is gone and the change stands, then what stands in the way here where the notice says so); and one
     * dismiss, which asks the model to take the notice it was drawn for ([IphoneTrustModel.dismissKitWiped]) and nothing
     * else. The dismiss's id holds the notice's mark ([IphoneForm.noticeMark]), never the account, so that a dismiss kept
     * from an earlier notice finds no row of its id once another notice is on show. Nothing where there is no notice.
     */
    private fun kitWiped(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot): List<IphoneRow> {
        val notice = s.kitWiped
        val mark = form.noticeMark(notice) ?: return emptyList()
        if (notice == null) return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("frame.kitWiped.account", IphoneText.Plain(notice.email), true, false)
        rows += IphoneRow.Line("frame.kitWiped.line.1", IphoneText.of(notice.line), IphoneLineLook.ERROR)
        notice.whyHere?.let { rows += IphoneRow.Line("frame.kitWiped.line.2", IphoneText.of(it), IphoneLineLook.PLAIN) }
        rows += form.press("frame.kitWiped.dismiss.$mark", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            model.dismissKitWiped(notice)
            run.done()
        }
        return rows
    }

    /**
     * The notice that the server's policy forbids a copy of the vault on devices and this device's copy is gone
     * ([AppSnapshot.policyWipe]), as the phone's other app draws it above every screen, a block of its own: a gap that
     * keeps it out of the box of any line above it, the shared code's lines
     * ([io.silencelen.andvari.core.app.PolicyWipeNotice.lines]) in its order and words, none added, dropped or reordered,
     * each in the plain look (it says what happened, it is not a fault), then one quiet dismiss (drawn as a link, as the
     * wiped kit's), the only thing that takes it away ([IphoneTrustModel.dismissPolicyWipe]). The ids hold the notice's mark ([IphoneForm.policyWipeMark]), never
     * the server's name, so that a dismiss kept from an earlier drawing finds no row once another notice stands, and the
     * model's dismiss acts only on the notice it is handed. Nothing otherwise.
     */
    private fun policyWipe(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot): List<IphoneRow> {
        val notice = s.policyWipe
        val mark = form.policyWipeMark(notice) ?: return emptyList()
        if (notice == null) return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Gap("frame.policyWipe.gap")
        notice.lines.forEachIndexed { i, line ->
            rows += IphoneRow.Line("frame.policyWipe.line.${i + 1}", IphoneText.of(line), IphoneLineLook.PLAIN)
        }
        rows += form.press("frame.policyWipe.dismiss.$mark", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
            model.dismissPolicyWipe(notice)
            run.done()
        }
        return rows
    }

    /**
     * The first notice that old stores an earlier version left could not be deleted ([AppSnapshot.oldData]), as the
     * phone's other app draws it above every screen while the person is still to be told
     * ([io.silencelen.andvari.core.app.OldDataLeft.tellNow]): the title, the body, a quiet Try again
     * ([IphoneActions.retryOldDataRemoval]) and a quiet Continue ([IphoneActions.acknowledgeOldData]), both enabled only
     * while the engine is not busy. The presses' ids hold the notice's mark ([IphoneForm.oldDataMark]), never the stores,
     * and a press acts only while the notice it was drawn for is still the one on show, so that a press kept from an
     * earlier drawing does nothing once the notice was acknowledged or went. Once told, Settings
     * keeps the quiet note in its place. Nothing otherwise.
     */
    private fun oldDataNotice(form: IphoneForm, now: () -> AppSnapshot, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val old = s.oldData?.takeIf { it.tellNow }
        val mark = form.oldDataMark(old) ?: return emptyList()
        if (old == null) return emptyList()
        val free = !s.busy
        return listOf(
            IphoneRow.Title("frame.oldData.title", IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_TITLE), true, false),
            IphoneRow.Line("frame.oldData.body", IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_BODY), IphoneLineLook.PLAIN),
            form.press("frame.oldData.tryAgain.$mark", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                if (now().oldData === old) actions.retryOldDataRemoval()
                run.done()
            },
            form.press("frame.oldData.continue.$mark", IphoneSentences.placeholder(IphonePlaceholder.CONTINUE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                if (now().oldData === old) actions.acknowledgeOldData()
                run.done()
            },
        )
    }

    /** The answer [r] as a part of an id: its kind and its name. */
    private fun resultMark(r: IntentResult): String {
        val name = (r as? Enum<*>)?.name ?: "answer"
        return (r::class.simpleName ?: "result") + "." + name
    }

    /**
     * A short mark of the account kept here ([AppSnapshot.keptSignedOut]), for ids only: 64-bit FNV-1a over the kept
     * copy's mark, written in base 36, never the mark itself; "none" where nothing is kept.
     */
    private fun keptMark(s: AppSnapshot): String {
        val mark = s.keptSignedOut?.keptMark ?: return "none"
        var hash = 0xcbf29ce484222325uL
        for (c in mark) hash = (hash xor c.code.toULong()) * 0x100000001b3uL
        return hash.toString(36)
    }

    /**
     * The fault's close. Its id holds the fault's line and vault, so that a close read for one fault finds no row of its
     * own once another fault has taken its place, and acts on nothing. The same line said in place on the screen goes
     * with it, since it was left out above for the fault's sake.
     */
    private fun dismissFault(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, fault: WentWrong): IphoneRow.Press =
        form.press(
            "frame.wentWrong.dismiss." + fault.line.name + "." + (fault.vaultId ?: "none"),
            IphoneSentences.placeholder(IphonePlaceholder.DISMISS),
            null,
            IphonePressStyle.QUIET,
            true,
            false,
            emptyList(),
        ) { _, run ->
            val held = model.wentWrong.value
            if (held != null && held.line == fault.line && held.vaultId == fault.vaultId) {
                model.dismissWentWrong()
                if (model.saidOn(now())?.takeIf { it.section == null }?.words?.own == fault.line) model.clearSaid()
            }
            run.done()
        }
}
