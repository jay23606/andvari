package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DeviceLinkLateCancel
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The page of a device link made on this phone from Settings' card Your devices, in Android's order: the way back, which
 * leaves the link ([IphoneTrustModel.leaveDeviceLink]); the title; while the link runs, the time it has left; then by
 * its state the engine's line, the picture to scan, the link as text and Copy; the line
 * that a new device picked the link up; on the step of the new device's six digits, the engine's line, the field, what
 * was said under the link and Verify, which sends a ready text once ([IphoneActions.submitDeviceDigits]); the lines of a
 * on the step of approval, the line that names the new device, the master password field, what was said under the link
 * and the press that approves with that password ([IphoneActions.approveDeviceLink]), then, where fingerprint or face
 * is offered, the press that approves by the system's prompt ([IphoneActions.approveDeviceLinkWithBiometrics]), both off
 * while an approval is awaited; once approved, the two lines and Done; the lines of a
 * link that ended and the press that closes it; and, while the link runs, what was said under the link (where neither
 * Verify nor the approval stands) and Cancel last.
 */
internal object IphoneDeviceLinkRows {
    const val ROOT = "vault.deviceLink"
    const val BACK = "$ROOT.back"
    const val TITLE = "$ROOT.title"
    const val TIME_LEFT = "$ROOT.timeLeft"
    const val LINE = "$ROOT.line"
    const val PICTURE = "$ROOT.picture"
    const val AS_TEXT = "$ROOT.asText"
    const val LINK = "$ROOT.link"
    const val COPY = "$ROOT.copy"
    const val CLAIMED = "$ROOT.claimed"
    const val DONE = "$ROOT.done"
    const val ENDED = "$ROOT.ended"
    const val DISMISS = "$ROOT.dismiss"
    const val SAID = "$ROOT.said"
    const val CANCEL = "$ROOT.cancel"
    const val DIGITS = "$ROOT.digits"

    /** Verify's id carries the link's number after it: a press kept from one link is never one of the next. */
    const val VERIFY = "$ROOT.verify"

    /** The approval's line, the master password field, and the press whose id carries the link's number after it. */
    const val APPROVE_LINE = "$ROOT.approve.line"
    const val MASTER_FIELD = "$ROOT.password"
    const val APPROVE = "$ROOT.approve"

    /** The press that approves with fingerprint or face, whose id carries the link's number after it too. */
    const val APPROVE_BIOMETRIC = "$ROOT.approveBiometric"

    /** The lines once the new device is approved. */
    const val APPROVED_LINE = "$ROOT.approved.line"
    const val APPROVED_NEXT = "$ROOT.approved.next"

    /** What a key of this page carries before the link's number. */
    private const val MARK = "+deviceLink"

    /**
     * Every look of the vault's own pages but the device link, as the vault's list holds them
     * ([IphoneVaultRows.showsButForDeviceLink], the one place they are written): the vault is open, no engine screen but
     * a link stands, and nothing else is over it.
     */
    fun alone(place: Place, snapshot: AppSnapshot): Boolean = IphoneVaultRows.showsButForDeviceLink(place, snapshot)

    /** The page is drawn: a device link stands, and it is the only reason the vault's own pages are not. */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean = snapshot.account?.deviceLink != null && alone(place, snapshot)

    /** The mark of the link on show for a key of this page: the number [model] gives the link of [snapshot]. */
    fun keyMark(model: IphoneTrustModel, snapshot: AppSnapshot): String =
        MARK + (model.deviceLinkNumber(snapshot.account?.deviceLink)?.toString() ?: "-")

    /** The link still runs: leaving the page cancels it. An approved or ended link is over here. */
    fun running(host: DeviceLinkHost): Boolean =
        host is DeviceLinkHost.Shown || host is DeviceLinkHost.Claimed || host is DeviceLinkHost.TypeDigits || host is DeviceLinkHost.Approvable

    /**
     * A text Verify sends, by Android's rule: with every ASCII space taken out, exactly six ASCII digits. The engine
     * gives one try only and digits that differ end the link, so no other text is ever sent; a ready text is sent
     * untouched, its spaces too.
     */
    fun digitsReady(typed: String): Boolean {
        val d = typed.filter { it != ' ' }
        return d.length == 6 && d.all { it in '0'..'9' }
    }

    /** The time left in whole seconds, rounded up, never below 0. */
    fun secondsLeft(ms: Long): Long = (maxOf(0L, ms) + 999) / 1000

    /** The time left's line, with a line of its own for one second. */
    fun timeLeftLine(ms: Long): IphoneText =
        counted(secondsLeft(ms), IphonePlaceholder.DEVICE_LINK_TIME_LEFT, IphonePlaceholder.DEVICE_LINK_TIME_LEFT_ONE)

    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) { frame(rows(form, model, now(), actions)) }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val host = s.account?.deviceLink ?: return emptyList()
        val number = model.deviceLinkNumber(host) ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.leaveDeviceLink() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_ADD), true, false)
        val running = running(host)
        if (running) rows += IphoneRow.Line(TIME_LEFT, timeLeftLine(model.deviceLinkTimeLeftMs()), IphoneLineLook.QUIET)
        when (host) {
            is DeviceLinkHost.Shown -> {
                rows += IphoneRow.Line(LINE, IphoneSentences.line(host.line), IphoneLineLook.PLAIN)
                // Read for this build only, from the engine, for the link that stands now.
                val link = model.deviceLinkToShow(number)
                if (link != null) {
                    // The picture asks the engine at each drawing and keeps no copy of the link.
                    rows += IphoneRow.Picture(PICTURE, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_QR)) {
                        model.deviceLinkToShow(number)?.encodeToByteArray()
                    }
                    rows += IphoneRow.Line(AS_TEXT, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_AS_TEXT), IphoneLineLook.QUIET)
                    rows += IphoneRow.Line(LINK, IphoneText.Plain(link), IphoneLineLook.MONO)
                    rows += form.clipPress(COPY, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_COPY), null, IphonePressStyle.QUIET, true, { model.clipboardClearMs() }) {
                        model.deviceLinkToShow(number)
                    }
                }
            }
            is DeviceLinkHost.Claimed -> rows += IphoneRow.Line(
                CLAIMED,
                IphoneText.ph(IphonePlaceholder.DEVICE_LINK_CLAIMED, ItemText.label(host.deviceName), ItemText.label(host.platform.wireName)),
                IphoneLineLook.PLAIN,
            )
            is DeviceLinkHost.TypeDigits -> {
                rows += IphoneRow.Line(LINE, IphoneSentences.line(host.line), IphoneLineLook.PLAIN)
                val verify = "$VERIFY.$number"
                rows += form.input(DIGITS, IphoneSentences.placeholder(IphonePlaceholder.CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, verify)
                said(model, s)?.let { rows += it }
                val sent = listOf(DIGITS)
                rows += form.press(verify, IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE), null, IphonePressStyle.MAIN, !s.busy, false, sent) { texts, run ->
                    val typed = texts[DIGITS].orEmpty()
                    // A text that is not ready is never sent, and the field keeps it; a sent one is forgotten at its end.
                    if (digitsReady(typed)) actions.submitDeviceDigits(number, typed) { run.answered(sent) } else run.done()
                }
            }
            is DeviceLinkHost.Approvable -> {
                // The line names the press of fingerprint or face exactly where this page draws it (the same value below).
                val approveLine = if (host.biometricsOffered) IphonePlaceholder.DEVICE_LINK_APPROVE_WITH_BIOMETRIC else IphonePlaceholder.DEVICE_LINK_APPROVE
                rows += IphoneRow.Line(
                    APPROVE_LINE,
                    IphoneText.ph(approveLine, ItemText.label(host.deviceName), ItemText.label(host.platform.wireName)),
                    IphoneLineLook.PLAIN,
                )
                val approve = "$APPROVE.$number"
                rows += form.input(MASTER_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.PASSWORD, false, true, false, false, approve)
                said(model, s)?.let { rows += it }
                val sent = listOf(MASTER_FIELD)
                // One ask at a time: while an approval (by either way) or a Verify of digits is awaited, both presses are off.
                val free = !s.busy && !model.deviceLinkApprovalAwaited && !model.deviceLinkVerifyAwaited
                rows += form.press(approve, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_APPROVE_BUTTON), null, IphonePressStyle.MAIN, free, false, sent) { texts, run ->
                    val typed = texts[MASTER_FIELD].orEmpty()
                    // An empty field asks nothing; a sent password is forgotten by the field at the ask's end, whatever it is.
                    if (typed.isNotEmpty()) actions.approveDeviceLink(number, typed) { run.answered(sent) } else run.done()
                }
                // Fingerprint or face, only where the standing state offers it: the system prompt names the new device.
                if (host.biometricsOffered) {
                    rows += form.press("$APPROVE_BIOMETRIC.$number", IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
                        actions.approveDeviceLinkWithBiometrics(number) { run.done() }
                    }
                }
            }
            is DeviceLinkHost.Approved -> {
                // A cancel that came after the approval left and did not drop the link says its own line in place of the
                // approval's, alone: the new device may be approved.
                val said = when (host.lateCancel) {
                    null -> IphonePlaceholder.DEVICE_LINK_APPROVED
                    DeviceLinkLateCancel.NOT_CONFIRMED -> IphonePlaceholder.DEVICE_LINK_APPROVED_CANCEL_UNCONFIRMED
                }
                rows += IphoneRow.Line(APPROVED_LINE, IphoneText.ph(said, ItemText.label(host.deviceName)), IphoneLineLook.PLAIN)
                if (host.lateCancel == null) {
                    rows += IphoneRow.Line(APPROVED_NEXT, IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_APPROVED_NEXT), IphoneLineLook.QUIET)
                }
                rows += closePress(form, DONE, IphonePlaceholder.DONE, number, actions)
            }
            is DeviceLinkHost.Ended -> {
                endedLines(host, model.api.retryAfterSeconds()).forEachIndexed { n, line -> rows += IphoneRow.Line("$ENDED.$n", line, IphoneLineLook.PLAIN) }
                rows += closePress(form, DISMISS, IphonePlaceholder.DISMISS, number, actions)
            }
        }
        if (running) {
            if (host !is DeviceLinkHost.TypeDigits && host !is DeviceLinkHost.Approvable) said(model, s)?.let { rows += it }
            rows += form.press(CANCEL, IphoneSentences.key(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !s.busy, false, emptyList()) { _, run ->
                actions.cancelDeviceLink(number) { run.done() }
            }
        }
        return rows
    }

    /**
     * The title of the system prompt that approves the new device of [host] with fingerprint or face, as Android builds
     * it: the device's name cleaned as this page's lines clean it ([ItemText.label]), so that no direction mark or line
     * break of it reaches the prompt raw, and the platform's wire name.
     */
    fun approvalReason(host: DeviceLinkHost.Approvable): String =
        fillTemplate(IphoneDesignWords.DEVICE_APPROVAL_PROMPT, listOf(ItemText.label(host.deviceName), host.platform.wireName))

    /** What was said under the link's section on this page. */
    private fun said(model: IphoneTrustModel, s: AppSnapshot): IphoneRow? =
        model.saidIn(s, SaidSection.DEVICE_LINK)?.let { IphoneSentences.said(it) }?.let { IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }

    /** The press that closes an approved or ended link ([IphoneActions.dismissDeviceLink]). */
    private fun closePress(form: IphoneForm, id: String, label: IphonePlaceholder, number: Long, actions: IphoneActions): IphoneRow =
        form.press(id, IphoneSentences.placeholder(label), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run ->
            actions.dismissDeviceLink(number)
            run.done()
        }

    /**
     * What this phone says when its link ended, as Android says it: the engine's own line where it gives one (a link
     * refused as one of too many requests, with the wait), in place of the outcome's lines; the outcome's lines otherwise.
     */
    fun endedLines(host: DeviceLinkHost.Ended, retryAfterSeconds: Int): List<IphoneText> =
        host.line?.let { listOfNotNull(IphoneOutcomeWords.tooManyLine(it, true, retryAfterSeconds)) } ?: when (host.outcome) {
            DeviceLinkHostEnd.CANCELLED -> listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_CANCELLED))
            DeviceLinkHostEnd.CODE_MISMATCH -> listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_CANCELLED), IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_DIGITS_DIFFERED))
            DeviceLinkHostEnd.EXPIRED -> listOf(IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_EXPIRED))
            DeviceLinkHostEnd.DID_NOT_CHECK_OUT -> listOf(IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_DID_NOT_CHECK_OUT))
            DeviceLinkHostEnd.CLAIM_BEFORE_UPDATE -> listOf(IphoneSentences.placeholder(IphonePlaceholder.DEVICE_LINK_CLAIM_BEFORE_UPDATE))
            DeviceLinkHostEnd.PROOF_REFUSED -> listOf(IphoneSentences.key(CopyKey.DEVICE_LINK_PROOF_REFUSED))
        }
}
