package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.deviceDay

/**
 * The recovery kit's page ([KitScreen]), in the journey ([EntryScreen.Kit], ids under [ENTRY]) and with a vault open
 * ([io.silencelen.andvari.core.app.AccountSnapshot.kit], ids under [VAULT]), in the Android app's order. While the model
 * covers the kit, only the cover: the background's cover on the reveal, its line and the main press that shows the kit
 * again; the fault's cover on the reveal or confirm step, its line alone. Otherwise, above every step: the line that an earlier kit no longer works,
 * in the error look, or, for a new kit made after three wrong entries, a plain status line ([IphoneRow.Line.announceKey]); the refusal's lines and
 * the idle warning, each in the error look; then the step. Making: its line with a spinner.
 * Not made: the line by the kit's reason, with the vault open what the recovery section said of it, the line that names
 * the account and the server, the master password and the main press that makes the kit again. The reveal draws the kit from the model's hold and its press on to the confirming
 * ([reveal]); the confirm draws the fields to type groups back and its one press ([confirm]). While the phone's screen
 * is captured ([IphoneTrustModel.screenCaptured]), the reveal is not built: one line stands in its place.
 */
internal object IphoneKitRows {
    /** The prefix of every id of the journey's kit. */
    const val ENTRY = "kit."

    /** The prefix of every id of a kit with a vault open. */
    const val VAULT = "vault.kit."

    /** The announce key of the plain line above a new kit made after three wrong entries: it has one appearance. */
    const val NEW_KIT_ANNOUNCED = "newKit"

    /** The announce key of the line on the reveal after a screenshot of the kit: it has one appearance. */
    const val SCREENSHOT_ANNOUNCED = "kitScreenshot"

    /** A kit stands over the open vault at [place]: whatever else the vault has open, the kit is drawn. */
    fun showsInVault(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null && snapshot.account?.kit != null

    /** The journey's kit, under [key]; [frame] puts the rows above every screen in front. */
    fun entry(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) {
            val s = now()
            frame(rows(form, model, ENTRY, s, (s.entry as? EntryScreen.Kit)?.kit, actions))
        }

    /** The kit made with the vault open, under [key]. */
    fun vault(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) {
            // The key is the vault list's: the page names itself.
            form.page("kit")
            val s = now()
            frame(rows(form, model, VAULT, s, s.account?.kit?.takeIf { s.phase == AppPhase.UNLOCKED }, actions))
        }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, p: String, s: AppSnapshot, kit: KitScreen?, actions: IphoneActions): List<IphoneRow> {
        kit ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        val covered = model.kitCovered.value
        val byFault = model.kitCoveredByFault.value
        // The background's cover stands only over the reveal: the confirm shows no kit, and a person leaves it to read the
        // kit where they saved it. The fault's cover stands over both.
        if (covered && (kit.step == KitStep.REVEAL || (byFault && kit.step == KitStep.CONFIRM))) {
            IphoneSentences.kitCovered(true, byFault)?.let { rows += IphoneRow.Line(p + "covered", it, IphoneLineLook.PLAIN) }
            // The fault's cover: the kit was closed, and nothing shows it again.
            if (!byFault) {
                rows += form.press(p + "showAgain", IphoneSentences.placeholder(IphonePlaceholder.KIT_SHOW_AGAIN), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run ->
                    actions.uncoverKit()
                    run.done()
                }
            }
            return rows
        }
        kit.earlierKitVoidLine?.let {
            // A new kit after three wrong entries is no failure: a plain line in its own raised panel, with no symbol and no
            // tone's border, the form of the lock screen's line after five wrong answers. Any other earlier kit: red.
            // It follows the person's third wrong entry, so it is a status line that a screen reader says once.
            val newKit = it == CopyKey.KIT_NEW_AFTER_THREE_WRONG
            val look = if (newKit) IphoneLineLook.PLAIN else IphoneLineLook.ERROR
            rows += IphoneRow.Line(p + "void", IphoneSentences.key(it), look, announceKey = if (newKit) NEW_KIT_ANNOUNCED else null)
            rows += IphoneRow.Gap(p + "voidGap")
        }
        val notKept = kit.notKeptLine
        if (notKept != null) {
            rows += IphoneRow.Line(p + "notKept", IphoneSentences.key(notKept), IphoneLineLook.ERROR)
            model.kitRefusal.value?.let { IphoneSentences.kitRefusal(it) }?.let { rows += IphoneRow.Line(p + "refusal", it, IphoneLineLook.ERROR) }
            kit.notKeptHoldsLine?.let { rows += IphoneRow.Line(p + "holds", IphoneSentences.key(it), IphoneLineLook.ERROR) }
            rows += IphoneRow.Gap(p + "notKeptGap")
        }
        IphoneSentences.kitIdleWarning(model.kitIdleWarning.value)?.let { rows += IphoneRow.Line(p + "idle", it, IphoneLineLook.ERROR) }
        when (kit.step) {
            KitStep.MAKING -> rows += IphoneRow.Waiting(p + "making", IphoneSentences.placeholder(IphonePlaceholder.KIT_MAKING), true, false, 0)
            // With the vault open the kit's page covers Settings, so what the recovery section said (why Make a new kit
            // made none) is said here; the journey's page has no such section.
            KitStep.NOT_MADE -> rows += notMade(form, p, s, kit, if (p == VAULT) model.saidIn(s, SaidSection.RECOVERY)?.let { IphoneSentences.said(it) } else null, actions)
            // While the phone's screen is captured the reveal is not built: its line stands in the kit's place.
            KitStep.REVEAL -> rows += if (model.screenIsCaptured) hiddenWhileCaptured(p) else reveal(form, model, p, s, kit, actions)
            KitStep.CONFIRM -> rows += confirm(form, model, p, s, kit, actions)
        }
        return rows
    }

    /**
     * The confirm step of [kit]: the title that names the groups to type, or, where the engine says this is the check of
     * a kit come back after a lock and an unlock ([KitScreen.resumedLine]), that line as the title, the engine's key as
     * given, with the sentence that names the groups under it as a plain line; the tries line, quiet, only after a wrong
     * entry; what the press answered ([SaidSection.KIT_CHECK]), in the error look, with no panel; one field per group to
     * type, labelled with the group's number, shown as typed but never learned or suggested, in a fixed-width face; last,
     * the main press, which hands every field to [IphoneActions.confirmKit] for [kit], the kit at the tap, exactly as
     * typed and in the order of the groups to type. The press lets every field go at the tap, whatever follows; a field
     * with nothing but spaces asks nothing.
     */
    private fun confirm(form: IphoneForm, model: IphoneTrustModel, p: String, s: AppSnapshot, kit: KitScreen, actions: IphoneActions): List<IphoneRow> {
        val fields = List(kit.groupsToType.size) { p + "group" + it }
        val rows = ArrayList<IphoneRow>()
        val resumed = kit.resumedLine
        if (resumed != null) {
            rows += IphoneRow.Title(p + "resumed", IphoneSentences.key(resumed), false, false)
            kit.confirmLine?.let { rows += IphoneRow.Line(p + "titleLine", IphoneSentences.line(it), IphoneLineLook.PLAIN) }
        } else {
            kit.confirmLine?.let { rows += IphoneRow.Title(p + "title", IphoneSentences.line(it), false, false) }
        }
        if (kit.failedTries > 0) rows += IphoneRow.Line(p + "tries", IphoneText.ph(IphonePlaceholder.KIT_FAILED_TRIES, kit.failedTries.toString()), IphoneLineLook.QUIET)
        model.saidIn(s, SaidSection.KIT_CHECK)?.let { IphoneSentences.said(it) }?.let { rows += IphoneRow.Line(p + "checkSaid", it, IphoneLineLook.ERROR) }
        kit.groupsToType.forEachIndexed { i, n ->
            rows += form.input(fields[i], IphoneText.ph(IphonePlaceholder.KIT_GROUP_FIELD, n.toString()), IphoneInputKind.NO_LEARN, true, false, false, false, null, kitText = true)
        }
        rows += form.press(p + "confirm", IphoneText.ph(IphonePlaceholder.KIT_CONFIRM), null, IphonePressStyle.MAIN, !s.busy, s.busy, fields) { texts, run ->
            val groups = fields.map { texts[it].orEmpty() }
            run.answered(fields)
            if (groups.none { it.isBlank() }) actions.confirmKit(kit, groups)
        }
        return rows
    }

    /**
     * The reveal of [kit], read from the model's hold ([IphoneTrustModel.kitHold]) and only while the hold says [kit] is
     * the kit under the clock and may be drawn; otherwise nothing. In Android's order: the title; the keep-private line
     * in the caution look; the email and the server, each a value in its own line; the date after its label; the groups
     * as one numbered, large code row, built from the hold's arrays at this drawing and kept by nothing here; the
     * picture to scan, whose read answers the hold's bytes of [kit] only while the hold may still show [kit] and copies
     * nothing; the account's ID line; the how-to-recover line; the quiet line of what printing hands over; the second
     * press, off while the engine is busy, whose tap gives the kit's printed page ([page]) made at the tap; the
     * main press, which asks [IphoneActions.proceedKitToConfirm] for [kit], the kit at the tap. After a screenshot of
     * [kit] ([IphoneTrustModel.screenshotTaken]), the line that the screenshot is a copy of the kit, in the caution look,
     * right under the title; a screen reader says it once.
     */
    private fun reveal(form: IphoneForm, model: IphoneTrustModel, p: String, s: AppSnapshot, kit: KitScreen, actions: IphoneActions): List<IphoneRow> {
        val hold = model.kitHold
        if (!hold.reveal(kit)) return emptyList()
        val madeAt = hold.madeAtMs ?: return emptyList()
        val idLine = hold.accountIdLine ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(p + "title", IphoneSentences.key(CopyKey.KIT_TITLE), false, false)
        if (model.screenshotTakenOf(kit)) {
            rows += IphoneRow.Line(p + "screenshot", IphoneSentences.placeholder(IphonePlaceholder.KIT_SCREENSHOT_TAKEN), IphoneLineLook.CAUTION, announceKey = SCREENSHOT_ANNOUNCED)
        }
        rows += IphoneRow.Line(p + "keepPrivate", IphoneSentences.key(CopyKey.KIT_KEEP_PRIVATE), IphoneLineLook.CAUTION)
        rows += IphoneRow.Gap(p + "privateGap")
        rows += IphoneRow.Line(p + "email", IphoneText.Plain(kit.email), IphoneLineLook.PLAIN)
        rows += IphoneEntryRows.instanceRows(p + "server", kit.instance)
        rows += IphoneRow.Moment(p + "madeOn", IphoneSentences.kitMadeOn(""), madeAt)
        rows += IphoneRow.Gap(p + "dateGap")
        rows += IphoneRow.Code(p + "groups", IphoneText.Plain(""), List(hold.groupCount) { hold.group(it)?.concatToString().orEmpty() }, true, true)
        rows += IphoneRow.Gap(p + "groupsGap")
        // Android's picture has no description, so the row is not announced.
        rows += IphoneRow.Picture(p + "picture", null) { hold.qrPayloadFor(kit) }
        rows += IphoneRow.Gap(p + "pictureGap")
        rows += IphoneRow.Line(p + "accountId", IphoneSentences.line(idLine), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line(p + "howToRecover", IphoneSentences.key(CopyKey.KIT_HOW_TO_RECOVER), IphoneLineLook.PLAIN)
        rows += IphoneRow.Gap(p + "recoverGap")
        // What printing hands over, said before the press that prints, as on Android.
        rows += IphoneRow.Line(p + "printHandsOver", IphoneSentences.placeholder(IphonePlaceholder.KIT_PRINT_HANDS_OVER_IPHONE), IphoneLineLook.QUIET)
        rows += form.pagePress(p + "print", IphoneSentences.placeholder(IphonePlaceholder.KIT_PRINT), null, IphonePressStyle.SECOND, !s.busy) { page(hold, kit) }
        rows += form.press(p + "savedNext", IphoneSentences.placeholder(IphonePlaceholder.KIT_SAVED_NEXT), null, IphonePressStyle.MAIN, !s.busy, false, emptyList()) { _, run ->
            actions.proceedKitToConfirm(kit)
            run.done()
        }
        return rows
    }

    /**
     * In the place of the reveal while the phone's screen is captured ([IphoneTrustModel.screenCaptured]): the line that
     * the kit is hidden, and nothing of the kit: no groups, no picture, no press that prints it. Nothing of the kit is
     * read for it. Once the capture ends, the reveal is built again, with no press asked of the person.
     */
    private fun hiddenWhileCaptured(p: String): List<IphoneRow> =
        listOf(IphoneRow.Line(p + "hiddenWhileCaptured", IphoneSentences.placeholder(IphonePlaceholder.KIT_HIDDEN_WHILE_CAPTURED), IphoneLineLook.PLAIN))

    /**
     * The printed page of [kit], in the order the Android app prints it, made from [hold] at this call and only while the
     * hold shows [kit] (its reveal held, the kit under the clock, uncovered, the app on show): the title, which also names
     * the print job; the keep-private line; the email; the server's name with its address; the date, as the calendar day
     * in the phone's time zone; the groups, four to a line, each after its number; the picture to scan, the hold's own
     * array, which the hold wipes when it lets go; the account's ID line; the how-to-recover line. Nothing is kept here.
     */
    private fun page(hold: KitHold, kit: KitScreen): IphonePrintPage? {
        if (!hold.shows(kit)) return null
        val madeAt = hold.madeAtMs ?: return null
        val idLine = hold.accountIdLine ?: return null
        val picture = hold.qrPayloadFor(kit) ?: return null
        val groups = ArrayList<String>()
        for (i in 0 until hold.groupCount) groups += "${i + 1}: " + (hold.group(i) ?: return null).concatToString()
        val title = IphoneSentences.key(CopyKey.KIT_TITLE).shown()
        val server = if (kit.instance.name.isEmpty()) kit.instance.origin else kit.instance.name + " (" + kit.instance.origin + ")"
        val day = deviceDay(madeAt)
        val above = listOf(
            title,
            IphoneSentences.key(CopyKey.KIT_KEEP_PRIVATE).shown(),
            kit.email,
            server,
            IphoneSentences.kitMadeOn(day).shown(),
        ) + groups.chunked(4).map { it.joinToString("   ") }
        val below = listOf(IphoneSentences.line(idLine).shown(), IphoneSentences.key(CopyKey.KIT_HOW_TO_RECOVER).shown())
        return IphonePrintPage(title, above + below, picture, above.size)
    }

    /**
     * The step on which the kit was not made: the line by its reason, or, where three wrong entries on the check voided
     * the kit ([KitScreen.checkFailed]), whatever the reason, the line that the master password makes a new kit; directly after it, where [said] is given, why the
     * kit was not made, in the error look the Recovery card gives its own answer; the account and the server the master
     * password is for (each a value in its slot, never in an id); the master password, hidden, its return key the press;
     * the main press, which asks [IphoneActions.retryKit] once for [kit], the kit at the tap, with the password exactly as
     * typed, and lets the field go at every end. An empty field asks nothing. The press's own answer is said above the
     * page, and asking it lets go of [said], so the two never stand together.
     */
    private fun notMade(form: IphoneForm, p: String, s: AppSnapshot, kit: KitScreen, said: IphoneText?, actions: IphoneActions): List<IphoneRow> {
        val field = p + "password"
        val retry = p + "retry"
        val line = when {
            kit.checkFailed -> IphoneSentences.key(CopyKey.KIT_THREE_WRONG_ENTER_PASSWORD)
            kit.reason == KitReason.REPLACED_ELSEWHERE -> IphoneSentences.placeholder(IphonePlaceholder.KIT_REPLACED_ELSEWHERE)
            else -> IphoneSentences.placeholder(IphonePlaceholder.KIT_NOT_MADE)
        }
        return listOfNotNull(
            IphoneRow.Line(p + "notMade", line, IphoneLineLook.PLAIN),
            said?.let { IphoneRow.Line(p + "notMadeSaid", it, IphoneLineLook.ERROR) },
            IphoneRow.Gap(p + "notMadeGap"),
            IphoneRow.Line(p + "account", IphoneText.of(CopyKey.MASTER_PASSWORD_FOR, kit.email, kit.instance.name, kit.instance.origin), IphoneLineLook.PLAIN),
            form.input(field, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, retry),
            form.press(retry, IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY), null, IphonePressStyle.MAIN, !s.busy, s.busy, listOf(field)) { texts, run ->
                val typed = texts[field].orEmpty()
                if (typed.isEmpty()) run.done() else actions.retryKit(kit, typed) { run.answered(listOf(field)) }
            },
        )
    }
}
