package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AddressMismatchFor
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AssistKeyChange
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.client.pin.TrustGateWording

/**
 * The rows of the entry screens, one function for each screen, drawn as the phone draws that screen: the same rows in
 * the same order, the same words, and the same calls. Each press calls the plain call of [IphoneActions] that the
 * phone's button makes, with the screen object of the list it was built in. Each build reads the snapshot on show when
 * it runs ([IphoneForm] builds the list again at a tap), so that a tap acts only as the screen stands at that moment.
 */
internal object IphoneEntryRows {
    /** The system symbol that leads the words of the first screen's invite choice ([IphoneRow.Press.symbol]). */
    const val SYMBOL_INVITE = "qrcode.viewfinder"

    /** The system symbol that leads the words of the first screen's choice of an account on the public instance, under each of its labels. */
    const val SYMBOL_CREATE_ACCOUNT = "person.crop.circle.badge.plus"

    /** The system symbol that leads the words of the first screen's own-server choice. */
    const val SYMBOL_OWN_SERVER = "server.rack"

    /**
     * The first screen: its notices first, where any stands ([firstRunNotices]), then the app's mark at its full size, then the three ways in as equal choices, none chosen in advance (the invite; an account on the public
     * instance, only in a build that has one; the person's own server), a gap, the sign-in as text below them, and the
     * resume of a request for the operator's help where one waits; last, while it is open, the confirmation to remove the
     * operator's account held on this phone, over the screen. Each is enabled only while the engine is not [busy].
     * A phone never takes a server's setup link, so no choice for one is drawn. The rows stand in the middle of the
     * screen, as the phone's column does.
     */
    fun firstRun(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, true, false, false) { frame(firstRunRows(form, now, actions)) }

    private fun firstRunRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.FirstRun ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        // Any notice is read first, so all of them stand above the mark; with none, the mark stands at the top.
        rows += firstRunNotices(form, s, screen, enabled, actions)
        rows += mark("firstRun", IphoneMarkSize.FULL)
        rows += choice(form, "firstRun.invite", IphoneText.of(CopyKey.FIRST_SCAN_INVITE), null, enabled, SYMBOL_INVITE) { actions.openInviteEntry(screen) }
        if (screen.offersPublicInstance) rows += createAccount(form, screen, enabled, actions)
        rows += choice(form, "firstRun.ownServer", IphoneText.of(CopyKey.FIRST_OWN_SERVER), null, enabled, SYMBOL_OWN_SERVER) { actions.openOwnServer(screen) }
        rows += IphoneRow.Gap("firstRun.gap")
        rows += form.press("firstRun.signIn", IphoneText.of(CopyKey.FIRST_SIGN_IN), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.openSignIn(screen)
            run.done()
        }
        if (screen.operatorHelpWaiting) {
            rows += form.press("firstRun.resumeHelp", IphoneSentences.placeholder(IphonePlaceholder.RESUME_OPERATOR_HELP), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.resumeOperatorHelp(screen) { run.done() }
            }
        }
        heldOperatorAsk(form, screen, enabled, actions)?.let { rows += it }
        return rows
    }

    /**
     * The confirmation to remove the operator's account held on this phone, over the screen while it is open: the shared
     * code's line of what is lost, a danger answer that asks the model's removal (which removes only the account the
     * question stands for, and closes the question where the held account changed), and a cancel that keeps it. The
     * danger answer's id carries the mark of the held account's lines ([heldMark]), so a tap kept from a list that showed
     * another account's lines finds no row of its id and does nothing. The danger answer is disabled while the engine is
     * busy; the cancel never is.
     */
    private fun heldOperatorAsk(form: IphoneForm, screen: EntryScreen.FirstRun, enabled: Boolean, actions: IphoneActions): IphoneRow.Ask? {
        val words = IphoneSentences.removeHeldAsked(actions.removeHeldAsked, screen.heldAsOperator) ?: return null
        val h = screen.heldAsOperator ?: return null
        val id = "firstRun.heldOperator.ask"
        val body = words.lines.mapIndexed { i, line -> IphoneRow.Line("$id.line.$i", line, IphoneLineLook.PLAIN) }
        val confirm = words.confirm ?: IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELD_REMOVE_CONFIRM)
        val yes = form.press("$id.remove.${heldMark(h)}", confirm, null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
            actions.removeHeldOperator { run.done() }
        }
        val no = form.press("$id.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            actions.keepHeldOperator()
            run.done()
        }
        val question = words.title ?: IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELD_REMOVE)
        return IphoneRow.Ask(id, question, body, yes, no, true)
    }

    /**
     * The first screen's notices, above its mark and its choices and in the phone's order, each announced and with its close: what the
     * screen says once after a journey that ended by itself; the session this device could not confirm, in the words that
     * do not say "sign in again" while a way out that signs the kept account out stands; what a recovery the person left
     * came to (an error unless the reset went through); the account deleted here; and a deletion whose outcome nobody can
     * tell yet, with the engine's offer to forget that account under it ([IphoneAskRows.forgetUnknown]). One close takes them all away ([IphoneActions.dismissNotice]); it acts on the screen of the build at the
     * tap, and is disabled while the engine is busy. The account a verified card names as its server's operator, held
     * locked on this phone, stands between the session not confirmed and the late recovery for as long as it is held: it
     * has no close, and its one action only opens the confirmation to remove it ([IphoneActions.askRemoveHeldOperator]).
     * The notice that this device's saved sign-in could not be read ([IphoneActions.savedSignInUnreadable]) stands after
     * a wiped kit's way out and before the late recovery, with a close of its own that asks only the model
     * ([IphoneActions.dismissSavedSignInNotice]).
     */
    private fun firstRunNotices(form: IphoneForm, s: AppSnapshot, screen: EntryScreen.FirstRun, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        fun add(id: String, text: IphoneText, tone: IphoneTone) {
            val close = form.press("$id.dismiss", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.dismissNotice(screen)
                run.done()
            }
            rows += IphoneRow.Notice(id, text, tone, true, close, null)
        }
        screen.notice?.let { add("firstRun.notice", noticeLine(it), IphoneTone.PLAIN) }
        val notConfirmed = (if (signOutWayOutStands(s)) screen.sessionNotConfirmedBesideSignOut else null)
            ?: CopyKey.SESSION_NOT_CONFIRMED.takeIf { screen.sessionNotConfirmed }
        notConfirmed?.let { add("firstRun.sessionNotConfirmed", IphoneSentences.key(it), IphoneTone.PLAIN) }
        screen.heldAsOperator?.let { h ->
            val remove = form.press("firstRun.heldOperator.remove.${heldMark(h)}", IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELD_REMOVE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.askRemoveHeldOperator()
                run.done()
            }
            rows += IphoneRow.Notice("firstRun.heldOperator", IphoneSentences.line(h.line), IphoneTone.PLAIN, true, null, remove)
        }
        // A recovery kit was wiped and the notice above names what stands in the way here: its way out, on this screen.
        rows += kitWipedWayOut(form, s, actions)
        // The saved sign-in could not be read at the start (the key that sealed it is gone): never left unsaid. Its close
        // asks only the model, so it stays enabled while the engine is busy, as the phone's other app keeps it.
        IphoneSentences.savedSignInUnreadable(actions.savedSignInUnreadable)?.let { line ->
            val close = form.press("firstRun.savedSignInUnreadable.dismiss", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.dismissSavedSignInNotice()
                run.done()
            }
            rows += IphoneRow.Notice("firstRun.savedSignInUnreadable", line, IphoneTone.PLAIN, true, close, null)
        }
        screen.lateRecovery?.let {
            add("firstRun.lateRecovery", IphoneSentences.line(it.line), if (it.result == LateRecoveryResult.RESET) IphoneTone.PLAIN else IphoneTone.ERROR)
        }
        screen.accountDeleted?.let { add("firstRun.accountDeleted", IphoneSentences.line(it.line), IphoneTone.PLAIN) }
        screen.deletionOutcomeUnknown?.let {
            add("firstRun.deletionUnknown", IphoneSentences.line(it.line), IphoneTone.PLAIN)
            // The engine's offer to forget that account on this phone, directly under its notice.
            rows += IphoneAskRows.forgetUnknown("firstRun.deletionForget", enabled, form, actions)
        }
        return rows
    }

    /**
     * A short mark of the lines the list shows for the held account [h]: its notice's line and the question's line of
     * what is lost, as they are shown. 64-bit FNV-1a over the text's characters (each line, then a line break), written in
     * base 36: the same on every platform. The ids of the two presses that lead to a removal carry it, so that a tap
     * stands only for the account whose lines its list showed.
     */
    private fun heldMark(h: HeldOperatorAccount): String {
        var hash = 0xcbf29ce484222325uL
        for (text in listOf(IphoneSentences.line(h.line).shown(), IphoneText.of(h.removeLine).shown())) {
            for (c in text + "\n") hash = (hash xor c.code.toULong()) * 0x100000001b3uL
        }
        return hash.toString(36)
    }

    private fun noticeLine(notice: FirstRunNotice): IphoneText =IphoneSentences.placeholder(
        when (notice) {
            FirstRunNotice.RECOVERY_STOPPED -> IphonePlaceholder.RECOVERY_CHECK_STOPPED
            FirstRunNotice.SIGNED_OUT_BY_SERVER -> IphonePlaceholder.NOTICE_SIGNED_OUT_BY_SERVER
            FirstRunNotice.OPERATOR_NEEDS_COMPUTER -> IphonePlaceholder.NOTICE_OPERATOR_NEEDS_COMPUTER
        },
    )

    /**
     * The way out the notice that a kit was wiped names ([io.silencelen.andvari.core.app.KitWipedNotice.wayOut]), drawn
     * by [IphoneAskRows.wayOut] under ids that hold the notice's mark ([IphoneForm.noticeMark]): only while the kept
     * session the notice named is still the one kept here ([namedKeptStands]), and not where the frame's said line already
     * draws the same way out for its answer ([IphoneActions.frameSaidResult]), so that it never stands twice. The removal
     * of the operator's account held here is left to the first screen's own card, as [IphoneAskRows.wayOut] does there.
     */
    private fun kitWipedWayOut(form: IphoneForm, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val notice = s.kitWiped ?: return emptyList()
        val way = notice.wayOut ?: return emptyList()
        if (!namedKeptStands(s)) return emptyList()
        if (actions.frameSaidResult(s)?.let { KeptStops.wayOut(it) } == way) return emptyList()
        val mark = form.noticeMark(notice) ?: return emptyList()
        return IphoneAskRows.wayOut(way, s, "firstRun.kitWiped.wayOut.$mark", form, actions)
    }

    /**
     * The kept session the notice that a kit was wiped named is still the one kept here: the mark it named equals the
     * kept session's mark now (the first screen's [AppSnapshot.keptSignedOut], or the lock screen's prompt), and neither
     * is empty. Compared only; never shown. A notice that names no kept session offers no way out that acts on one.
     */
    private fun namedKeptStands(s: AppSnapshot): Boolean {
        val wiped = s.kitWiped ?: return false
        val named = wiped.namedKept?.takeIf { it.isNotEmpty() } ?: return false
        val kept = (s.keptSignedOut ?: s.locked?.prompt)?.keptMark?.takeIf { it.isNotEmpty() } ?: return false
        return named == kept
    }

    /**
     * A way out that signs the kept account OUT stands on the screen: the notice that a kit was wiped names that way out
     * for the kept session that is still the one here (the same mark, neither empty; compared only, never shown).
     */
    internal fun signOutWayOutStands(s: AppSnapshot): Boolean {
        val wiped = s.kitWiped ?: return false
        return wiped.wayOut == KeptWayOut.SIGN_OUT_KEPT_ACCOUNT && namedKeptStands(s)
    }

    /**
     * The second choice, as the public instance says: open (also while its mode is not known yet, which is never shown as
     * closed: the call asks the server); full, in the design's words and disabled; closed or by invitation only, which the
     * design gives no words for, disabled in the iPhone's own lines as the Android app draws them. Closed is said before
     * full, and full before invitation only.
     */
    private fun createAccount(form: IphoneForm, screen: EntryScreen.FirstRun, enabled: Boolean, actions: IphoneActions): IphoneRow.Press {
        val signup = screen.signup
        val line = IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT_LINE)
        val label: IphoneText
        val under: IphoneText
        val open: Boolean
        when {
            signup.mode == JoinMode.CLOSED -> {
                label = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_CLOSED)
                under = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_CLOSED_LINE)
                open = false
            }
            signup.full -> {
                label = IphoneText.of(CopyKey.FIRST_SIGNUP_FULL)
                under = line
                open = false
            }
            signup.mode == JoinMode.INVITATION_ONLY -> {
                label = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY)
                under = IphoneSentences.firstSignupInvitationOnlyLine()
                open = false
            }
            else -> {
                label = IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT)
                under = line
                open = true
            }
        }
        return form.press("firstRun.createAccount", label, under, IphonePressStyle.CHOICE, enabled && open, false, emptyList(), emptyList(), symbol = SYMBOL_CREATE_ACCOUNT) { _, run ->
            actions.createAccountOnAndvari(screen) { run.done() }
        }
    }

    /** One of the first screen's equal choices that moves to another screen, the system symbol [symbol] leading its words: its run ends at once. */
    private fun choice(form: IphoneForm, id: String, label: IphoneText, under: IphoneText?, enabled: Boolean, symbol: String, call: () -> Unit): IphoneRow.Press =
        form.press(id, label, under, IphonePressStyle.CHOICE, enabled, false, emptyList(), emptyList(), symbol = symbol) { _, run ->
            call()
            run.done()
        }

    /**
     * "Already have an account? Sign in": a title, the three ways in as the phone's second buttons, a gap and a quiet
     * back. Each is enabled only while the engine is not [busy]; none is ever hidden, and the screen says no line.
     */
    fun signInChoice(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signInChoiceRows(form, now, actions)) }

    private fun signInChoiceRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignInChoice ?: return emptyList()
        val enabled = !s.busy
        return listOf(
            mark("signInChoice"),
            IphoneRow.Title("signInChoice.title", IphoneText.of(CopyKey.FIRST_SIGN_IN), false, false),
            move(form, "signInChoice.link", CopyKey.SIGN_IN_LINK_DEVICE, enabled) { actions.openLinkDevice(screen) },
            move(form, "signInChoice.password", CopyKey.SIGN_IN_PASSWORD, enabled) { actions.openPasswordSignIn(screen) },
            move(form, "signInChoice.forgot", CopyKey.SIGN_IN_FORGOT, enabled) { actions.openForgot(screen) },
        ) + leave(form, "signInChoice", enabled, actions)
    }

    /**
     * "Forgot your master password?": a title, the kit and the operator's help as the phone's second buttons, a gap and
     * a quiet back. Each is enabled only while the engine is not [busy]; none is ever hidden, and the screen says no line.
     */
    fun forgot(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(forgotRows(form, now, actions)) }

    private fun forgotRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.Forgot ?: return emptyList()
        val enabled = !s.busy
        return listOf(
            mark("forgot"),
            IphoneRow.Title("forgot.title", IphoneText.of(CopyKey.SIGN_IN_FORGOT), false, false),
            move(form, "forgot.kit", CopyKey.SIGN_IN_SCAN_KIT, enabled) { actions.openKitEntry(screen) },
            move(form, "forgot.operator", CopyKey.LOST_PASSWORD_AND_KIT, enabled) { actions.openAskOperator(screen) },
        ) + leave(form, "forgot", enabled, actions)
    }

    /**
     * "Email and master password": the choice of the server first. A title; the public instance as a second button and a
     * gap, only where this build offers one; a small heading for the person's own server, its address field (a web
     * address, monospaced) and the main button that sends the address trimmed; a gap and a quiet back. An address that is
     * blank once trimmed asks the engine nothing. Each press is enabled only while the engine is not [busy]; a sign-in and
     * a request for the operator's help draw the same rows.
     */
    fun signInServer(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signInServerRows(form, now, actions)) }

    private fun signInServerRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignInServer ?: return emptyList()
        val enabled = !s.busy
        val address = "signInServer.address"
        val rows = ArrayList<IphoneRow>()
        rows += mark("signInServer")
        rows += IphoneRow.Title("signInServer.title", IphoneText.of(CopyKey.SIGN_IN_SERVER_TITLE), false, false)
        if (screen.offersPublicInstance) {
            rows += form.press("signInServer.public", IphoneSentences.placeholder(IphonePlaceholder.PUBLIC_INSTANCE_CHOICE), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.choosePublicInstance(screen) { run.done() }
            }
            rows += IphoneRow.Gap("signInServer.publicGap")
        }
        rows += IphoneRow.Title("signInServer.own", IphoneText.of(CopyKey.FIRST_OWN_SERVER), true, false)
        rows += form.input(address, IphoneSentences.placeholder(IphonePlaceholder.SERVER_ADDRESS_FIELD), IphoneInputKind.ADDRESS, true, false, false, false, null)
        rows += form.press("signInServer.connect", IphoneSentences.placeholder(IphonePlaceholder.SUBMIT_ADDRESS), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(address)) { typed, run ->
            val trimmed = typed[address].orEmpty().trim()
            if (trimmed.isEmpty()) run.done() else actions.chooseOwnServer(screen, trimmed) { run.done() }
        }
        rows += leave(form, "signInServer", enabled, actions)
        return rows
    }

    /**
     * "Use your own server": the title, the address field (a web address, monospaced, never echoed) and the main button
     * that sends the address trimmed for the screen at the tap; a gap and a quiet back. An address that is blank once
     * trimmed asks the engine nothing. The press is enabled only while the engine is not [busy], and drawn busy while it
     * is. A new address opens the Trust Gate; what the engine says of any other answer stands where the frame puts it.
     */
    fun ownServer(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(ownServerRows(form, now, actions)) }

    private fun ownServerRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.OwnServer ?: return emptyList()
        val enabled = !s.busy
        val address = "ownServer.address"
        return listOf(
            mark("ownServer"),
            IphoneRow.Title("ownServer.title", IphoneText.of(CopyKey.FIRST_OWN_SERVER), false, false),
            form.input(address, IphoneSentences.placeholder(IphonePlaceholder.SERVER_ADDRESS_FIELD), IphoneInputKind.ADDRESS, true, false, false, false, null),
            form.press("ownServer.connect", IphoneSentences.placeholder(IphonePlaceholder.SUBMIT_ADDRESS), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(address)) { typed, run ->
                val trimmed = typed[address].orEmpty().trim()
                if (trimmed.isEmpty()) run.done() else actions.submitServerAddress(screen, trimmed) { run.done() }
            },
        ) + leave(form, "ownServer", enabled, actions)
    }

    /**
     * The password screen of a sign-in: the title (the plain one until an address is typed, then
     * the prompt's own for the typed address, trimmed), the instance as the phone names it (its name where it has one,
     * its origin monospaced, and the mark that only the server vouches for the name), the address (echoed, so that the
     * title follows it; its return key moves to the password), the password (never echoed, with the eye; its return key
     * presses the send), the main button and the way out. The send is enabled only while the engine is not [busy]; it
     * hands the address trimmed and the password exactly as typed to [IphoneActions.submitSignIn] for the screen at the
     * tap, and at the answer, whatever it is, the password is forgotten and the address kept.
     *
     * Once the server asks for the two-step code, the same screen draws the same title, instance and address, then no
     * password: while the step's code is not spent, the code (monospaced, never echoed) and its own send, which hands the
     * code trimmed to [IphoneActions.submitSignInCode] for the screen at the tap and forgets it at the answer (a code
     * blank once trimmed asks nothing); once it is spent, the line that says so and a press that goes back to start the
     * sign-in again, enabled while the engine is not [busy] and never drawn busy. The way out follows as on the password.
     */
    fun signIn(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signInRows(form, now, actions)) }

    private fun signInRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignIn ?: return emptyList()
        val enabled = !s.busy
        val email = "signIn.email"
        val password = "signIn.password"
        val send = "signIn.send"
        val code = "signIn.code"
        val codeSend = "signIn.codeSend"
        val spentLine = IphoneSentences.signInCodeSpent(screen.codeNeeded && actions.signInCodeSpent)
        val spent = spentLine != null
        val typed = form.echoed(email)
        val label = screen.prompt.instance
        val rows = ArrayList<IphoneRow>()
        rows += mark("signIn")
        val title = if (typed.isBlank()) IphoneText.of(CopyKey.SIGN_IN_PASSWORD) else IphoneText.of(screen.prompt.titleFor(typed.trim()))
        rows += IphoneRow.Title("signIn.title", title, false, false)
        if (label.name.isNotEmpty()) rows += IphoneRow.Line("signIn.instance", IphoneText.Plain(label.name), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line("signIn.origin", IphoneText.Plain(originBreaks(label.origin)), IphoneLineLook.MONO)
        if (label.selfNamed) rows += IphoneRow.Line("signIn.selfNamed", IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF), IphoneLineLook.QUIET)
        val emailNext = when {
            !screen.codeNeeded -> password
            spent -> null
            else -> code
        }
        rows += form.input(email, IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.USERNAME, false, false, false, true, emailNext)
        if (!screen.codeNeeded) {
            rows += form.input(password, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, send)
            rows += form.press(send, IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(email, password)) { texts, run ->
                actions.submitSignIn(screen, texts[email].orEmpty().trim(), texts[password].orEmpty()) { run.answered(listOf(password)) }
            }
        } else if (spentLine != null) {
            // The step's code was used by an answer that kept the code step on show: another code would only be refused as
            // stale, so the way back to the password stands where the code was asked.
            rows += IphoneRow.Line("signIn.codeSpent", spentLine, IphoneLineLook.PLAIN)
            rows += form.press("signIn.startAgain", IphoneSentences.placeholder(IphonePlaceholder.SIGN_IN_START_AGAIN), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, run ->
                actions.back()
                run.done()
            }
        } else {
            rows += form.input(code, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, codeSend)
            rows += form.press(codeSend, IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(code)) { texts, run ->
                // The form hands on a secret of spaces only as typed: a code that is blank once trimmed asks nothing.
                val trimmed = texts[code].orEmpty().trim()
                if (trimmed.isEmpty()) run.done() else actions.submitSignInCode(screen, trimmed) { run.answered(listOf(code)) }
            }
        }
        rows += leave(form, "signIn", enabled, actions)
        return rows
    }

    /**
     * The account takes new devices only by a link: the screen's title, its body as one line, a gap, the main press
     * that links this device instead ([IphoneActions.linkInstead] for the screen at the tap) and the second press that
     * cancels ([IphoneActions.back]). Both are enabled only while the engine is not [busy], and neither is ever drawn
     * busy: each moves to another screen. The screen takes no input.
     */
    fun linkRequired(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(linkRequiredRows(form, now, actions)) }

    private fun linkRequiredRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkRequired ?: return emptyList()
        val enabled = !s.busy
        return listOf(
            mark("linkRequired"),
            IphoneRow.Title("linkRequired.title", IphoneText.of(screen.title), false, false),
            IphoneRow.Line("linkRequired.body", IphoneSentences.line(screen.body), IphoneLineLook.PLAIN),
            IphoneRow.Gap("linkRequired.gap"),
            form.press("linkRequired.link", IphoneText.of(CopyKey.SIGN_IN_LINK_DEVICE), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, run ->
                actions.linkInstead(screen)
                run.done()
            },
            form.press("linkRequired.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.back()
                run.done()
            },
        )
    }

    /**
     * Connected to a typed server, signed out, in the phone's order: the instance as the sign-in names it (its name where
     * it has one, its origin monospaced, and the mark that only the server vouches for the name); a gap; then either the
     * main press that begins sign-up there ([IphoneActions.createAccountHere]) or, where the server takes no new account,
     * the line that says so and, where there is one, the line that says why; then the second press that signs in
     * ([IphoneActions.signInHere]); the way out. Each press asks for the screen at the tap and is enabled only while the
     * engine is not [busy]; the create press is drawn busy while it is. The screen takes no input.
     */
    fun server(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(serverRows(form, now, actions)) }

    private fun serverRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.Server ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += instanceRows("server", screen.instance)
        rows += IphoneRow.Gap("server.instanceGap")
        val notTaking = screen.notTaking
        if (notTaking == null) {
            rows += form.press("server.create", IphoneText.of(screen.createAccountLabel), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                actions.createAccountHere(screen) { run.done() }
            }
        } else {
            rows += IphoneRow.Line("server.notTaking", IphoneText.of(notTaking), IphoneLineLook.PLAIN)
            screen.notTakingWhy?.let { rows += IphoneRow.Line("server.notTakingWhy", IphoneText.of(it), IphoneLineLook.PLAIN) }
        }
        rows += form.press("server.signIn", IphoneText.of(screen.signInLabel), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.signInHere(screen) { run.done() }
        }
        rows += leave(form, "server", enabled, actions)
        return rows
    }

    /** A server as the sign-in names it: its name where it has one, its origin monospaced, and the self-named mark where it applies. */
    internal fun instanceRows(screen: String, label: InstanceLabel): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (label.name.isNotEmpty()) rows += IphoneRow.Line("$screen.instance", IphoneText.Plain(label.name), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line("$screen.origin", IphoneText.Plain(originBreaks(label.origin)), IphoneLineLook.MONO)
        if (label.selfNamed) rows += IphoneRow.Line("$screen.selfNamed", IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * The only place an invitation is taken, in the phone's order: the title; the scan row, enabled only while the
     * engine is not [busy], whose read text is sent once as scanned; a gap; the link field (a web address, monospaced,
     * echoed); the main button, enabled only while the field is not blank and the engine is not [busy] and drawn busy
     * while it is, which sends the field's text as it stands, as pasted, for the screen at the tap; a gap and a quiet
     * back. A device link or a recovery kit handed in here is refused by the engine and starts nothing.
     */
    fun inviteEntry(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(inviteEntryRows(form, now, actions)) }

    private fun inviteEntryRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.InviteEntry ?: return emptyList()
        val enabled = !s.busy
        val field = "inviteEntry.field"
        return listOf(
            mark("inviteEntry"),
            IphoneRow.Title("inviteEntry.title", IphoneText.of(CopyKey.FIRST_SCAN_INVITE), false, false),
            form.scan("inviteEntry.scan", IphoneText.ph(IphonePlaceholder.SCAN_OPEN), enabled) { text ->
                actions.submitInvite(screen, text, PayloadSource.SCANNED) {}
            },
            IphoneRow.Gap("inviteEntry.scanGap"),
            form.input(field, IphoneText.ph(IphonePlaceholder.LINK_FIELD), IphoneInputKind.ADDRESS, true, false, false, true, null),
            form.press("inviteEntry.paste", IphoneText.of(CopyKey.FIRST_PASTE_LINK), null, IphonePressStyle.MAIN, enabled && form.echoed(field).isNotBlank(), s.busy, listOf(field)) { typed, run ->
                val link = typed[field].orEmpty()
                if (link.isBlank()) run.done() else actions.submitInvite(screen, link, PayloadSource.PASTED) { run.done() }
            },
        ) + leave(form, "inviteEntry", enabled, actions)
    }

    /**
     * The only place a device link is taken, in the phone's order: the title; the scan row, enabled only while the engine
     * is not [busy], whose read code is sent once as scanned; the link field (a web address, monospaced, echoed); the
     * main button, enabled only while the field is not blank and the engine is not [busy] and drawn busy while it is,
     * which sends the field's text as it stands, as pasted, for the screen at the tap; a gap and a quiet back. An
     * invitation or a recovery kit handed in here is refused by the engine and starts nothing.
     */
    fun linkEntry(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(linkEntryRows(form, now, actions)) }

    private fun linkEntryRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkDeviceEntry ?: return emptyList()
        val enabled = !s.busy
        val field = "linkEntry.field"
        return listOf(
            mark("linkEntry"),
            IphoneRow.Title("linkEntry.title", IphoneText.of(CopyKey.SIGN_IN_LINK_DEVICE), false, false),
            form.scan("linkEntry.scan", IphoneText.ph(IphonePlaceholder.SCAN_OPEN), enabled) { code ->
                actions.submitDeviceLink(screen, code, PayloadSource.SCANNED) {}
            },
            form.input(field, IphoneText.ph(IphonePlaceholder.LINK_FIELD), IphoneInputKind.ADDRESS, true, false, false, true, null),
            form.press("linkEntry.continue", IphoneText.ph(IphonePlaceholder.CONTINUE), null, IphonePressStyle.MAIN, enabled && form.echoed(field).isNotBlank(), s.busy, listOf(field)) { typed, run ->
                val link = typed[field].orEmpty()
                if (link.isBlank()) run.done() else actions.submitDeviceLink(screen, link, PayloadSource.PASTED) { run.done() }
            },
        ) + leave(form, "linkEntry", enabled, actions)
    }

    /**
     * The only place a recovery kit is scanned or its text pasted, in the phone's order: the title; the scan row, enabled
     * only while the engine is not [busy], whose read code is sent once as scanned; the kit's text field (a secret:
     * monospaced, hidden until its eye is pressed, never echoed); the main button, enabled only while the engine is not
     * [busy] and drawn busy while it is, which sends the field's text exactly as typed, as pasted, for the screen at the
     * tap, and lets the text go at every answer (a blank text asks nothing). Then the kit typed by hand: a gap; the
     * account's email (echoed); the server's address (a web address, monospaced, echoed); the eleven groups (a secret:
     * monospaced, hidden until its eye is pressed, never echoed); the second button, enabled only while the email and
     * the address are not blank and the engine is not [busy], which sends the email and the address trimmed and the
     * groups exactly as typed for the screen at the tap, and lets the groups go at every answer while the email and the
     * address stay (blank groups ask nothing); a gap and a quiet back. Whoever holds a kit's text or its groups can take
     * its account, so neither is kept once it was answered, and neither press ever sends the other's fields.
     */
    fun kitEntry(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(kitEntryRows(form, now, actions)) }

    private fun kitEntryRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.KitEntry ?: return emptyList()
        val enabled = !s.busy
        val kitText = "kitEntry.text"
        val email = "kitEntry.email"
        val server = "kitEntry.server"
        val groups = "kitEntry.groups"
        val typedReady = enabled && form.echoed(email).isNotBlank() && form.echoed(server).isNotBlank()
        return listOf(
            mark("kitEntry"),
            IphoneRow.Title("kitEntry.title", IphoneText.of(CopyKey.SIGN_IN_SCAN_KIT), false, false),
            form.scan("kitEntry.scan", IphoneText.ph(IphonePlaceholder.SCAN_OPEN), enabled, kitCode = true) { code ->
                actions.submitKit(screen, code, PayloadSource.SCANNED) {}
            },
            form.input(kitText, IphoneText.ph(IphonePlaceholder.KIT_TEXT_FIELD), IphoneInputKind.NO_LEARN, true, true, false, false, null, kitText = true),
            form.press("kitEntry.continue", IphoneText.ph(IphonePlaceholder.CONTINUE), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(kitText)) { typed, run ->
                val pasted = typed[kitText].orEmpty()
                if (pasted.isBlank()) run.done() else actions.submitKit(screen, pasted, PayloadSource.PASTED) { run.answered(listOf(kitText)) }
            },
            IphoneRow.Gap("kitEntry.typedGap"),
            form.input(email, IphoneText.ph(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.EMAIL, false, false, false, true, null),
            form.input(server, IphoneText.ph(IphonePlaceholder.SERVER_ADDRESS_FIELD), IphoneInputKind.ADDRESS, true, false, false, true, null),
            form.input(groups, IphoneText.ph(IphonePlaceholder.KIT_GROUPS_FIELD), IphoneInputKind.NO_LEARN, true, true, false, false, null, kitText = true),
            form.press("kitEntry.typedContinue", IphoneText.ph(IphonePlaceholder.CONTINUE), null, IphonePressStyle.SECOND, typedReady, false, listOf(email, server, groups)) { typed, run ->
                // The groups go to the engine as typed: it ignores the spaces and line breaks among them, and nothing else.
                val kit = typed[groups].orEmpty()
                if (kit.isBlank()) {
                    run.done()
                } else {
                    actions.submitTypedKit(screen, typed[email].orEmpty().trim(), typed[server].orEmpty().trim(), kit) { run.answered(listOf(groups)) }
                }
            },
        ) + leave(form, "kitEntry", enabled, actions)
    }

    /**
     * A device link claimed and waiting for the other device, in the phone's order: the server as the sign-in names it,
     * the line that says this device waits, and the quiet press that gives the link up ([IphoneActions.startOver]),
     * enabled only while the engine is not [busy] and never drawn busy. A claimed link has no way back, so the list
     * draws none and refuses the system's own. The screen takes no input.
     */
    fun linkWaiting(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, true, false) { frame(linkWaitingRows(form, now, actions)) }

    private fun linkWaitingRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkDeviceWaiting ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("linkWaiting")
        rows += instanceRows("linkWaiting", screen.instance)
        rows += IphoneRow.Line("linkWaiting.line", IphoneSentences.placeholder(IphonePlaceholder.LINK_DEVICE_WAITING), IphoneLineLook.PLAIN)
        rows += form.press("linkWaiting.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.startOver()
            run.done()
        }
        return rows
    }

    /**
     * A device link that ended without linking this device, in the phone's order: the end's line ([linkEndedLine]); the
     * way out of an end for which something kept on this phone stands in the way ([KeptStops.linkWayOut],
     * [IphoneAskRows.wayOut]); the offer to forget an earlier account where the engine makes one
     * ([IphoneAskRows.earlierAccount]); a gap; the main press that starts another link ([IphoneActions.dismissLinkDevice]); only for an end whose line points
     * to the sign-in with the master password, the second press that opens it
     * ([IphoneActions.openPasswordSignInAfterLink]); the quiet press that starts over ([IphoneActions.startOver]). Each
     * press asks for the screen at the tap, is enabled only while the engine is not [busy] and is never drawn busy. The
     * phone draws no way back here and does not refuse the system's own, and neither does the list. The screen takes no
     * input.
     */
    fun linkEnded(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(linkEndedRows(form, now, actions)) }

    private fun linkEndedRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkDeviceEnded ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("linkEnded")
        rows += IphoneRow.Line("linkEnded.line", linkEndedLine(screen), IphoneLineLook.PLAIN)
        rows += IphoneAskRows.wayOut(KeptStops.linkWayOut(screen.outcome), s, "linkEnded.wayOut", form, actions)
        rows += IphoneAskRows.earlierAccount(s.earlierAccount, s, "linkEnded.earlier", form, actions)
        rows += IphoneRow.Gap("linkEnded.gap")
        rows += form.press("linkEnded.linkAgain", IphoneText.of(CopyKey.SIGN_IN_LINK_DEVICE), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, run ->
            actions.dismissLinkDevice(screen)
            run.done()
        }
        if (screen.outcome == LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL) {
            rows += form.press("linkEnded.passwordSignIn", IphoneText.of(CopyKey.SIGN_IN_PASSWORD), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.openPasswordSignInAfterLink(screen)
                run.done()
            }
        }
        rows += form.press("linkEnded.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.startOver()
            run.done()
        }
        return rows
    }

    /**
     * The line of the ended link of [screen] as it stands now: the engine's own line once the wait the server named for
     * too many requests is over ([EntryScreen.LinkDeviceEnded.lineNow]); otherwise the end's sentence, given what is left
     * of the screen's own wait (0 where it has none). The wait is the one kept with the screen, so a later wait of the app
     * does not change this line.
     */
    private fun linkEndedLine(screen: EntryScreen.LinkDeviceEnded): IphoneText {
        val wait = screen.wait
        if (screen.outcome == LinkDeviceEnd.TOO_MANY && wait != null && wait.over) screen.lineNow()?.let { return IphoneText.of(it) }
        return IphoneSentences.linkDeviceEnd(screen.outcome, wait?.secondsLeft() ?: 0)
    }

    /**
     * The digits to type into the other device, in the phone's order: the server as the sign-in names it; a gap; one
     * large code row, its label the line that says where to type them and its groups the screen's code cut into threes,
     * not numbered; the quiet press that gives the link up ([IphoneActions.startOver]), enabled only while the engine is
     * not [busy] and never drawn busy. The digits are typed on the other device and never confirmed here, so the list
     * has no press that confirms them. A claimed link has no way back, so the list draws none and refuses the system's
     * own. The screen takes no input.
     */
    fun linkCode(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, true, false) { frame(linkCodeRows(form, now, actions)) }

    private fun linkCodeRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkDeviceCode ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("linkCode")
        rows += instanceRows("linkCode", screen.instance)
        rows += IphoneRow.Gap("linkCode.gap")
        rows += IphoneRow.Code("linkCode.code", IphoneSentences.placeholder(IphonePlaceholder.LINK_CODE_TYPE_THERE), screen.code.chunked(3), false, true)
        rows += form.press("linkCode.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.startOver()
            run.done()
        }
        return rows
    }

    /**
     * The master password of the account being linked, once the other device approved, in the phone's order: the head,
     * which is the prompt's title (the account and the server's name), then the server's address whole on a line of its
     * own, with the self-named mark where it applies; or, where the prompt has no title, the server as the sign-in names
     * it (its address on its own line there too); then, while no code is needed, the
     * password field (with its eye, never echoed) and the main send, which hands the password exactly as typed to
     * [IphoneActions.submitLinkPassword] for the screen at the tap and lets it go at the answer (an empty password asks
     * nothing); while the code is needed, the code field (monospaced, never echoed) and its own send, which hands the
     * code trimmed to [IphoneActions.submitLinkCode] and lets it go at the answer (a code blank once trimmed asks
     * nothing; the password is never sent again with it). Each send is enabled only while the engine is not [busy] and is
     * drawn busy while it is. Last the quiet press that gives the link up ([IphoneActions.startOver]), enabled only while
     * the engine is not busy and never drawn busy. A claimed link has no way back, so the list draws none and refuses the
     * system's own.
     */
    fun linkPassword(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, true, false) { frame(linkPasswordRows(form, now, actions)) }

    private fun linkPasswordRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.LinkDevicePassword ?: return emptyList()
        val enabled = !s.busy
        val passwordField = "linkPassword.password"
        val send = "linkPassword.send"
        val code = "linkPassword.code"
        val codeSend = "linkPassword.codeSend"
        val label = screen.prompt.instance
        val title = screen.prompt.title
        val rows = ArrayList<IphoneRow>()
        rows += mark("linkPassword")
        if (title != null) {
            rows += IphoneRow.Title("linkPassword.title", IphoneText.of(title), false, false)
            rows += IphoneRow.Line("linkPassword.origin", IphoneText.Plain(originBreaks(label.origin)), IphoneLineLook.MONO)
            if (label.selfNamed) rows += IphoneRow.Line("linkPassword.selfNamed", IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF), IphoneLineLook.QUIET)
        } else {
            rows += instanceRows("linkPassword", label)
        }
        if (!screen.codeNeeded) {
            rows += form.input(passwordField, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, send)
            rows += form.press(send, IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(passwordField)) { texts, run ->
                val typed = texts[passwordField].orEmpty()
                if (typed.isEmpty()) run.done() else actions.submitLinkPassword(screen, typed) { run.answered(listOf(passwordField)) }
            }
        } else {
            rows += form.input(code, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, codeSend)
            rows += form.press(codeSend, IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(code)) { texts, run ->
                // The form hands on a secret of spaces only as typed: a code that is blank once trimmed asks nothing.
                val trimmed = texts[code].orEmpty().trim()
                if (trimmed.isEmpty()) run.done() else actions.submitLinkCode(screen, trimmed) { run.answered(listOf(code)) }
            }
        }
        rows += form.press("linkPassword.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.startOver()
            run.done()
        }
        return rows
    }

    /**
     * The server an invitation led to, where the person has no account yet, in the phone's order: the screen's headline
     * as the title; the server as the sign-in names it; a gap; the main press that begins sign-up there
     * ([IphoneActions.joinFromInvite]), drawn busy while the engine is [busy]; the second press that signs in to an
     * account the person already has there ([IphoneActions.signInFromInvite]); the way out. Each press asks for the
     * screen at the tap and is enabled only while the engine is not busy. The screen takes no input.
     */
    fun joinInvite(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(joinInviteRows(form, now, actions)) }

    private fun joinInviteRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.JoinInvite ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("joinInvite")
        rows += IphoneRow.Title("joinInvite.title", IphoneSentences.line(screen.headline), false, false)
        rows += instanceRows("joinInvite", screen.instance)
        rows += IphoneRow.Gap("joinInvite.instanceGap")
        rows += form.press("joinInvite.create", IphoneSentences.placeholder(IphonePlaceholder.CREATE_ACCOUNT_BUTTON), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
            actions.joinFromInvite(screen) { run.done() }
        }
        rows += form.press("joinInvite.signIn", IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.signInFromInvite(screen) { run.done() }
        }
        rows += leave(form, "joinInvite", enabled, actions)
        return rows
    }

    /**
     * The screen before a recovery kit recovers its account, in the phone's order: the screen's title (whose account, on
     * which server); quiet under it, that this sets a new master password for that account; the server as the sign-in
     * names it; a gap; the main press that recovers the account ([IphoneActions.confirmKitRecovery]) for the screen at
     * the tap, enabled only while the engine is not [busy] and drawn busy while it is; the way back. Nothing is sent
     * before that press. The screen takes no input.
     */
    fun kitRecover(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(kitRecoverRows(form, now, actions)) }

    private fun kitRecoverRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.KitRecover ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("kitRecover")
        rows += IphoneRow.Title("kitRecover.title", IphoneSentences.line(screen.title), false, false)
        rows += IphoneRow.Line("kitRecover.setsPassword", IphoneSentences.line(screen.setsPasswordLine), IphoneLineLook.QUIET)
        rows += instanceRows("kitRecover", screen.instance)
        rows += IphoneRow.Gap("kitRecover.instanceGap")
        rows += form.press("kitRecover.continue", IphoneSentences.placeholder(IphonePlaceholder.CONTINUE), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
            actions.confirmKitRecovery(screen) { run.done() }
        }
        rows += leave(form, "kitRecover", enabled, actions)
        return rows
    }

    /**
     * The new master password after a recovery was proved (by a kit or by the operator's help), in the phone's order:
     * the account's address as the title; the server as the sign-in names it; the new master password (never echoed,
     * with the eye and the strength lines) and the same again (never echoed, with the eye); a gap; the main press,
     * enabled only while the engine is not [busy] and drawn busy while it is; the quiet press that starts over
     * ([IphoneActions.startOver]), enabled only while the engine is not busy. There is no way back.
     *
     * At the tap the main press asks nothing for an empty first password; where the two are not exactly the same, it
     * asks nothing, the model says so ([IphoneActions.passwordsDiffer]) and both fields keep what was typed; else it
     * asks [IphoneActions.chooseReplacementPassword] once, for the screen at the tap, with the password exactly as
     * typed, and lets both fields go at every answer. The master password is the one secret everything rests on, so it
     * is never echoed and never kept once it was answered.
     */
    fun replacePassword(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(replacePasswordRows(form, now, actions)) }

    private fun replacePasswordRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.ReplacePassword ?: return emptyList()
        val enabled = !s.busy
        val newPasswordField = "replacePassword.new"
        val againField = "replacePassword.again"
        val go = "replacePassword.continue"
        val rows = ArrayList<IphoneRow>()
        rows += mark("replacePassword")
        rows += IphoneRow.Title("replacePassword.title", IphoneText.Plain(screen.email), false, false)
        rows += instanceRows("replacePassword", screen.instance)
        rows += form.input(newPasswordField, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, true, false, againField)
        rows += form.input(againField, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, false, false, go)
        rows += IphoneRow.Gap("replacePassword.gap")
        rows += form.press(go, IphoneSentences.placeholder(IphonePlaceholder.CONTINUE), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(newPasswordField, againField)) { texts, run ->
            val first = texts[newPasswordField].orEmpty()
            when {
                first.isEmpty() -> run.done()
                first != texts[againField].orEmpty() -> {
                    actions.passwordsDiffer()
                    run.done()
                }
                else -> actions.chooseReplacementPassword(screen, first) { run.answered(listOf(newPasswordField, againField)) }
            }
        }
        rows += form.press("replacePassword.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.startOver()
            run.done()
        }
        return rows
    }

    /**
     * The first step of sign-up, in the phone's order: the title; the server as the sign-in names it; where the account
     * will connect with someone, that person's text as it is, quiet; the address a code is sent to (echoed); where the
     * server asks for it, the age tick, enabled only while the engine is not [busy]; while the
     * proof of work runs, its note with a bar at the screen's percent; the main press, enabled only while the address is
     * not blank and the engine is not busy and drawn busy while it is, which sends the address trimmed and the tick as it
     * stands at the tap ([IphoneActions.startSignUp], once, for the screen at the tap; not ticked where no tick is asked);
     * the way out. The tick lives in the form, so it never outlives the screen and journey it was set on.
     */
    fun signUpEmail(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signUpEmailRows(form, now, actions)) }

    private fun signUpEmailRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignUpEmail ?: return emptyList()
        val enabled = !s.busy
        val email = "signUpEmail.email"
        val age = "signUpEmail.age"
        val send = "signUpEmail.send"
        val ageAsked = screen.ageConfirmRequired
        val rows = ArrayList<IphoneRow>()
        rows += mark("signUpEmail")
        rows += IphoneRow.Title("signUpEmail.title", IphoneText.of(CopyKey.SERVER_CREATE_ACCOUNT), false, false)
        rows += instanceRows("signUpEmail", screen.instance)
        screen.connectWith?.let { rows += IphoneRow.Line("signUpEmail.connectWith", IphoneText.Plain(it), IphoneLineLook.QUIET) }
        rows += form.input(email, IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.EMAIL, false, false, false, true, send)
        if (ageAsked) rows += form.tickRow(age, IphoneText.of(CopyKey.AGE_13_OR_OLDER), enabled)
        if (screen.provingWork) {
            rows += IphoneRow.Waiting("signUpEmail.work", IphoneText.ph(IphonePlaceholder.PROVING_WORK, screen.workPercent.toString()), false, true, screen.workPercent)
        }
        rows += form.press(send, IphoneSentences.placeholder(IphonePlaceholder.SEND_CODE), null, IphonePressStyle.MAIN, enabled && form.echoed(email).isNotBlank(), s.busy, listOf(email)) { texts, run ->
            val address = texts[email].orEmpty().trim()
            val ticked = ageAsked && form.ticked(age)
            if (address.isEmpty()) run.done() else actions.startSignUp(screen, address, ticked) { run.done() }
        }
        rows += leave(form, "signUpEmail", enabled, actions)
        return rows
    }

    /**
     * Asking the server's operator for help, in the phone's order: the title; the server as the sign-in names it; the
     * engine's line on who can help, quiet; the account's address (echoed); the main press, enabled only while the
     * address is not blank and the engine is not [busy] and drawn busy while it is, which sends the address trimmed
     * ([IphoneActions.requestOperatorHelp], once, for the screen at the tap; an address blank once trimmed asks nothing);
     * the way out. The screen's mailbox value is not drawn here and never sent.
     */
    fun askOperator(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(askOperatorRows(form, now, actions)) }

    private fun askOperatorRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.AskOperator ?: return emptyList()
        val enabled = !s.busy
        val email = "askOperator.email"
        val ask = "askOperator.ask"
        val rows = ArrayList<IphoneRow>()
        rows += mark("askOperator")
        rows += IphoneRow.Title("askOperator.title", IphoneText.of(CopyKey.ASK_THE_OPERATOR), false, false)
        rows += instanceRows("askOperator", screen.instance)
        rows += IphoneRow.Line("askOperator.whoCan", IphoneText.of(CopyKey.ASK_OPERATOR_WHO_CAN), IphoneLineLook.QUIET)
        rows += form.input(email, IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.EMAIL, false, false, false, true, ask)
        rows += form.press(ask, IphoneText.of(CopyKey.ASK_THE_OPERATOR), null, IphonePressStyle.MAIN, enabled && form.echoed(email).isNotBlank(), s.busy, listOf(email)) { texts, run ->
            val address = texts[email].orEmpty().trim()
            if (address.isEmpty()) run.done() else actions.requestOperatorHelp(screen, address) { run.done() }
        }
        rows += leave(form, "askOperator", enabled, actions)
        return rows
    }

    /**
     * The second step of sign-up, the code the server emailed, in the phone's order: the server as the sign-in names it;
     * the address as the person typed it, quiet; the engine's line to check spam, quiet; the screen's own line above the
     * code, quiet; the code field (monospaced, never echoed); the main press, enabled only while the engine is not [busy]
     * and drawn busy while it is, which hands the code trimmed to [IphoneActions.verifySignUpCode] for the screen at the
     * tap and lets it go at the answer (a code blank once trimmed asks nothing); the quiet press that asks for another
     * code ([IphoneActions.resendSignUpCode]), enabled only while the engine is not busy; the way out. The server answers
     * the same whether or not the address has an account, so the screen never says a code went to one.
     */
    fun signUpCode(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signUpCodeRows(form, now, actions)) }

    private fun signUpCodeRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignUpCode ?: return emptyList()
        val enabled = !s.busy
        val code = "signUpCode.code"
        val verify = "signUpCode.verify"
        val rows = ArrayList<IphoneRow>()
        rows += mark("signUpCode")
        rows += instanceRows("signUpCode", screen.instance)
        rows += IphoneRow.Line("signUpCode.email", IphoneText.Plain(screen.email), IphoneLineLook.QUIET)
        rows += IphoneRow.Line("signUpCode.spam", IphoneSentences.key(CopyKey.EMAIL_CHECK_SPAM), IphoneLineLook.QUIET)
        rows += IphoneRow.Line("signUpCode.codeLine", IphoneSentences.line(screen.codeLine), IphoneLineLook.QUIET)
        rows += form.input(code, IphoneSentences.placeholder(IphonePlaceholder.CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, verify)
        rows += form.press(verify, IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(code)) { texts, run ->
            // The form hands on a secret of spaces only as typed: a code that is blank once trimmed asks nothing.
            val trimmed = texts[code].orEmpty().trim()
            if (trimmed.isEmpty()) run.done() else actions.verifySignUpCode(screen, trimmed) { run.answered(listOf(code)) }
        }
        rows += form.press("signUpCode.resend", IphoneSentences.placeholder(IphonePlaceholder.RESEND_CODE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.resendSignUpCode(screen) { run.done() }
        }
        rows += leave(form, "signUpCode", enabled, actions)
        return rows
    }

    /**
     * The request for the operator's help, in the phone's order. Above every road: the server as the sign-in names it;
     * the address, quiet; the request's code as the screen's groups, and the engine's line to read it out, quiet; a gap.
     * Then the first road that holds, in this order:
     *
     * A change of the server's recovery key that the old key did not sign ([keyChangedRows]): the warning, with stop as
     * the main press. A request the server no longer knows ([unknownRows]): its line, wait and start again. A stop of the
     * operator's answer on this phone ([stopRows]): why, in the error look, with its way out, look again and the drop.
     *
     * Else the plain way: the request's own line (the screen's ended line where it has one, else its stage's); the one
     * line of a key change the old key signed; the replaced answer's line in the error look; while the request is held
     * with an end time, that time. At the stage that needs the emailed code: the engine's line to check spam, quiet; the
     * code field (monospaced, never echoed); the main press, enabled only while the engine is not [busy] and drawn busy
     * while it is, which hands the code trimmed to [IphoneActions.verifyOperatorHelp] for the screen at the tap and lets
     * it go at every answer (a code blank once trimmed asks nothing). At every other stage of a request that has not
     * ended: the second press that asks where the request stands ([IphoneActions.refreshOperatorHelp]). Last the quiet
     * press that drops the request ([IphoneActions.abandonOperatorHelp]). Each press is enabled only while the engine is
     * not busy. The screen has no way back. Each road's presses have ids of their own, so a press kept from one road acts
     * on nothing once the screen has turned to another.
     */
    fun operatorHelp(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(operatorHelpRows(form, now, actions)) }

    private fun operatorHelpRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.OperatorHelp ?: return emptyList()
        val enabled = !s.busy
        val change = screen.keyChange
        val warning = change?.warningTitle
        val unknown = screen.requestUnknown
        val stop = operatorHelpStopLine(screen)
        val road: List<IphoneRow> = when {
            change != null && warning != null -> keyChangedRows(form, s, screen, change, warning, actions)
            unknown != null -> unknownRows(form, s, screen, unknown, actions)
            stop != null -> stopRows(form, s, screen, stop, actions)
            else -> plainRows(form, s, screen, actions)
        }
        val rows = ArrayList<IphoneRow>()
        rows += mark("operatorHelp")
        rows += instanceRows("operatorHelp", screen.instance)
        rows += IphoneRow.Line("operatorHelp.email", IphoneText.Plain(screen.email), IphoneLineLook.QUIET)
        rows += IphoneRow.Code("operatorHelp.requestCode", IphoneText.Plain(""), screen.requestCode, false, false)
        rows += IphoneRow.Line("operatorHelp.readOut", IphoneSentences.key(CopyKey.REQUEST_CODE_READ_OUT), IphoneLineLook.QUIET)
        rows += IphoneRow.Gap("operatorHelp.gap")
        rows += road
        return rows
    }

    /**
     * The warning of a change of the server's recovery key that the old key did not sign: someone may have taken over the
     * server's recovery, so the request is stopped and nothing of an answer is opened. The title in the error look; the
     * body; a gap; stop as the main press, enabled only while the engine is not [busy] and drawn busy while it is, which
     * drops the request ([IphoneActions.abandonOperatorHelp]). Then keep waiting, quiet, which sends nothing and only puts
     * in its place the second press that asks where the request stands ([IphoneActions.refreshOperatorHelp]). That choice
     * is kept for this very screen object, so it is forgotten once the engine shows the request again.
     */
    private fun keyChangedRows(
        form: IphoneForm,
        s: AppSnapshot,
        screen: EntryScreen.OperatorHelp,
        change: AssistKeyChange,
        warning: CopyLine,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val enabled = !s.busy
        // The screen's own identity in the name: a new screen of the same journey starts without the choice.
        val waiting = "operatorHelp.keyChanged.waiting." + screen.hashCode()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("operatorHelp.keyChanged.title", IphoneSentences.line(warning), IphoneLineLook.ERROR)
        change.warningBody?.let { rows += IphoneRow.Line("operatorHelp.keyChanged.body", IphoneSentences.key(it), IphoneLineLook.PLAIN) }
        rows += IphoneRow.Gap("operatorHelp.keyChanged.gap")
        rows += form.press("operatorHelp.keyChanged.stop", IphoneSentences.key(change.stop), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
            actions.abandonOperatorHelp(screen)
            run.done()
        }
        if (form.flag(waiting)) {
            rows += form.press("operatorHelp.keyChanged.tryAgain", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.refreshOperatorHelp(screen) { run.done() }
            }
        } else {
            rows += form.press("operatorHelp.keyChanged.keepWaiting", IphoneSentences.key(change.keepWaiting), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                run.setFlag(waiting, true)
                run.done()
            }
        }
        return rows
    }

    /**
     * A request the server no longer knows: the screen's line in the error look in place of the stage's; wait, in the
     * second style, which asks where the request stands ([IphoneActions.refreshOperatorHelp]); start again, quiet, which
     * drops the request ([IphoneActions.abandonOperatorHelp]). Each enabled only while the engine is not busy.
     */
    private fun unknownRows(form: IphoneForm, s: AppSnapshot, screen: EntryScreen.OperatorHelp, unknown: CopyKey, actions: IphoneActions): List<IphoneRow> {
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("operatorHelp.unknown.line", IphoneSentences.key(unknown), IphoneLineLook.ERROR)
        rows += form.press("operatorHelp.unknown.wait", IphoneSentences.key(CopyKey.ASSIST_REQUEST_UNKNOWN_WAIT), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.refreshOperatorHelp(screen) { run.done() }
        }
        rows += form.press("operatorHelp.unknown.startAgain", IphoneSentences.key(CopyKey.ASSIST_REQUEST_UNKNOWN_START_AGAIN), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.abandonOperatorHelp(screen)
            run.done()
        }
        return rows
    }

    /**
     * Why the operator's answer cannot be used on this phone now, the first that is set in the phone's other app's order
     * (the held operator account, this phone's damaged copy, another account kept, keys this phone does not know, an
     * answer naming another account than the kept one, the identity fault); null while the request goes on.
     */
    private fun operatorHelpStopLine(screen: EntryScreen.OperatorHelp): CopyKey? =
        screen.operatorAccountHeld ?: screen.keptCopyDamaged ?: screen.anotherAccountKept ?: screen.keysNotKnownHere
            ?: screen.notTheKeptAccount ?: screen.identityFault

    /**
     * A stop of the operator's answer on this phone: the request is kept, and look again picks the answer up once the
     * way is clear. The stop's line in the error look; for keys this phone does not know, the line that says what can be
     * done; the screen's way out as the one way-out function draws it ([IphoneAskRows.wayOut], with its own confirmation
     * and hold); look again, in the second style, which asks where the request stands
     * ([IphoneActions.refreshOperatorHelp]); the drop, quiet ([IphoneActions.abandonOperatorHelp]). Each press is enabled
     * only while the engine is not busy.
     */
    private fun stopRows(form: IphoneForm, s: AppSnapshot, screen: EntryScreen.OperatorHelp, stop: CopyKey, actions: IphoneActions): List<IphoneRow> {
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("operatorHelp.stop.line", IphoneSentences.key(stop), IphoneLineLook.ERROR)
        if (stop == CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE) {
            rows += IphoneRow.Line("operatorHelp.stop.keysWayOut", IphoneSentences.placeholder(IphonePlaceholder.SIGN_IN_KEYS_WAY_OUT), IphoneLineLook.PLAIN)
        }
        rows += IphoneAskRows.wayOut(screen.wayOut, s, "operatorHelp.stop.wayOut", form, actions)
        rows += form.press("operatorHelp.stop.tryAgain", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.refreshOperatorHelp(screen) { run.done() }
        }
        rows += form.press("operatorHelp.stop.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.abandonOperatorHelp(screen)
            run.done()
        }
        return rows
    }

    /** The plain way's rows below the head rows (see [operatorHelp]). */
    private fun plainRows(form: IphoneForm, s: AppSnapshot, screen: EntryScreen.OperatorHelp, actions: IphoneActions): List<IphoneRow> {
        val enabled = !s.busy
        val code = "operatorHelp.code"
        val verify = "operatorHelp.verify"
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("operatorHelp.stage", operatorHelpLine(screen), IphoneLineLook.PLAIN)
        keyChangeLine(screen.keyChange)?.let { rows += IphoneRow.Line("operatorHelp.keyChange", it, IphoneLineLook.PLAIN) }
        screen.answerReplaced?.let { rows += IphoneRow.Line("operatorHelp.answerReplaced", IphoneSentences.key(it), IphoneLineLook.ERROR) }
        if (screen.stage == OperatorHelpStage.HOLDING && screen.holdEndsAtMs > 0) {
            // The stage's line above already says what the time is: the moment needs no label of its own.
            rows += IphoneRow.Moment("operatorHelp.holdEnds", IphoneText.Plain(""), screen.holdEndsAtMs)
        }
        if (screen.stage == OperatorHelpStage.CODE_NEEDED) {
            rows += IphoneRow.Line("operatorHelp.checkSpam", IphoneSentences.key(CopyKey.EMAIL_CHECK_SPAM), IphoneLineLook.QUIET)
            rows += form.input(code, IphoneSentences.placeholder(IphonePlaceholder.CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, verify)
            rows += form.press(verify, IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(code)) { texts, run ->
                // The form hands on a secret of spaces only as typed: a code that is blank once trimmed asks nothing.
                val trimmed = texts[code].orEmpty().trim()
                if (trimmed.isEmpty()) run.done() else actions.verifyOperatorHelp(screen, trimmed) { run.answered(listOf(code)) }
            }
        } else if (!operatorHelpEnded(screen.stage)) {
            rows += form.press("operatorHelp.tryAgain", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.refreshOperatorHelp(screen) { run.done() }
            }
        }
        rows += form.press("operatorHelp.startOver", IphoneSentences.placeholder(IphonePlaceholder.START_OVER), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.abandonOperatorHelp(screen)
            run.done()
        }
        return rows
    }

    /** The request's own line: the screen's line for a request that is over where it gives one, its stage's otherwise. */
    private fun operatorHelpLine(screen: EntryScreen.OperatorHelp): IphoneText = screen.endedLine?.let { IphoneSentences.key(it) } ?: when (screen.stage) {
        OperatorHelpStage.CODE_NEEDED -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_CODE_NEEDED)
        OperatorHelpStage.HOLDING -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_HOLDING)
        OperatorHelpStage.AWAITING_OPERATOR -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_AWAITING_OPERATOR)
        OperatorHelpStage.VETOED -> IphoneSentences.key(CopyKey.ASSIST_REQUEST_ENDED)
        OperatorHelpStage.EXPIRED -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_EXPIRED)
        OperatorHelpStage.DID_NOT_CHECK_OUT -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_DID_NOT_CHECK_OUT)
        OperatorHelpStage.OLD_SEAL -> IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELP_OLD_SEAL)
    }

    /** A request that is over (ended, expired, an answer that did not check out, one made before this version): nothing is left to wait for. */
    private fun operatorHelpEnded(stage: OperatorHelpStage): Boolean =
        stage == OperatorHelpStage.VETOED || stage == OperatorHelpStage.EXPIRED || stage == OperatorHelpStage.DID_NOT_CHECK_OUT ||
            stage == OperatorHelpStage.OLD_SEAL

    /**
     * The one line of a change of the server's recovery key that the old key signed, with the day of the signature as the
     * phone's language writes a day, in the phone's zone ([daySlot]; the words for a time that is not known where the time
     * is 0 or less); null for no change and for one the old key did not sign.
     */
    internal fun keyChangeLine(change: AssistKeyChange?): IphoneText? {
        val line = change?.line ?: return null
        return IphoneText.of(line, daySlot(change.rotatedAtMs))
    }

    /**
     * The new account's form, in the phone's order: the server as the sign-in names it; where a person sent the link,
     * the line that names them; the account's address as a quiet line where it is fixed, else its field (echoed); the
     * name (echoed) and the quiet line under it; the new master password (never echoed, with the eye and the strength
     * lines) and the same again (never echoed, with the eye); where the server asks for it, the age tick, enabled only
     * while the engine is not [busy]; a gap. Where the screen has no recovery question: the engine's line that only the
     * kit can recover the account and a gap. Where it has one: the question and its two choices ([recoveryRows]) and a
     * gap; the return key of the second password then leads to no press, so that an account is not made from the
     * keyboard past the question. Then the main press, enabled only while the engine is not busy and drawn busy while
     * it is. Last the way out.
     *
     * At the tap the press asks nothing for an empty first password (nor, as the form acts on no press whose sent
     * texts are not all filled, for an empty second one or a blank address); where the two passwords are not exactly the same,
     * it asks nothing, the model says so ([IphoneActions.passwordsDiffer]) and both fields keep what was typed; else it
     * asks [IphoneActions.createAccount] once, for the screen at the tap, with the fixed address (or the typed one
     * trimmed), the name trimmed, the password exactly as typed and the tick as the form holds it (not ticked where no
     * tick is asked), and lets both passwords go at every answer. The master password is the one secret everything
     * rests on, so it is never echoed and never kept once it was answered.
     */
    fun createAccount(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(createAccountRows(form, now, actions)) }

    private fun createAccountRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.CreateAccount ?: return emptyList()
        val enabled = !s.busy
        val emailField = "createAccount.email"
        val nameField = "createAccount.name"
        val newPasswordField = "createAccount.new"
        val againField = "createAccount.again"
        val age = "createAccount.age"
        val create = "createAccount.create"
        val fixed = screen.fixedEmail
        val ageAsked = screen.ageConfirmRequired
        val question = screen.recovery
        val rows = ArrayList<IphoneRow>()
        rows += mark("createAccount")
        rows += instanceRows("createAccount", screen.instance)
        screen.invitedBy?.let { rows += IphoneRow.Line("createAccount.invitedBy", IphoneText.ph(IphonePlaceholder.INVITED_BY, it), IphoneLineLook.PLAIN) }
        if (fixed != null) {
            rows += IphoneRow.Line("createAccount.fixedEmail", IphoneText.Plain(fixed), IphoneLineLook.QUIET)
        } else {
            rows += form.input(emailField, IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.EMAIL, false, false, false, true, nameField)
        }
        rows += form.input(nameField, IphoneSentences.placeholder(IphonePlaceholder.DISPLAY_NAME_FIELD), IphoneInputKind.NAME, false, false, false, true, newPasswordField)
        rows += IphoneRow.Line("createAccount.nameUnder", IphoneSentences.placeholder(IphonePlaceholder.DISPLAY_NAME_UNDER), IphoneLineLook.QUIET)
        rows += form.input(newPasswordField, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, true, false, againField)
        rows += form.input(againField, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, false, false, if (question == null) create else null)
        if (ageAsked) rows += form.tickRow(age, IphoneText.of(CopyKey.AGE_13_OR_OLDER), enabled)
        rows += IphoneRow.Gap("createAccount.fieldsGap")
        if (question == null) {
            rows += IphoneRow.Line("createAccount.kitOnly", IphoneSentences.key(CopyKey.RECOVERY_KIT_ONLY), IphoneLineLook.PLAIN)
            rows += IphoneRow.Gap("createAccount.kitOnlyGap")
        } else {
            rows += recoveryRows(form, screen, question, enabled, actions)
            rows += IphoneRow.Gap("createAccount.recovery.gap")
        }
        // The name is read from the form's echo, not sent with the press: a press acts only while every text it sends
        // is filled, and the engine takes an account with no name, as the phone does.
        val sends = listOfNotNull(emailField.takeIf { fixed == null }, newPasswordField, againField)
        rows += form.press(create, IphoneSentences.placeholder(IphonePlaceholder.CREATE_ACCOUNT_BUTTON), null, IphonePressStyle.MAIN, enabled, s.busy, sends) { texts, run ->
            val first = texts[newPasswordField].orEmpty()
            when {
                first.isEmpty() -> run.done()
                first != texts[againField].orEmpty() -> {
                    actions.passwordsDiffer()
                    run.done()
                }
                else -> {
                    val address = fixed ?: texts[emailField].orEmpty().trim()
                    val ticked = ageAsked && form.ticked(age)
                    val input = NewAccountInput(address, form.echoed(nameField).trim(), first, ticked)
                    actions.createAccount(screen, input) { run.answered(listOf(newPasswordField, againField)) }
                }
            }
        }
        rows += leave(form, "createAccount", enabled, actions)
        return rows
    }

    /**
     * Who can recover the new account: the question as a small heading; where the server's key changed unsigned, the
     * takeover's title in the error look and the shared code's line of what it means; then the two choices, each enabled
     * only while the engine is not busy. The mark is the engine's [EntryScreen.CreateAccount.whoCanRecover] alone and
     * the form keeps nothing of it: the operator's recovery gives the operator a way into the account, so it is turned
     * on only by the warning's own press with its tick. A tap on the choice not chosen asks the engine: only me again
     * ([IphoneActions.chooseOnlyMe]), or the warning ([IphoneActions.reviewOperatorRecovery]), which turns nothing on.
     * A tap on the chosen one asks nothing.
     */
    private fun recoveryRows(form: IphoneForm, screen: EntryScreen.CreateAccount, q: RecoveryQuestion, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("createAccount.recovery.question", IphoneSentences.key(q.question), true, false)
        q.takeoverTitle?.let {
            rows += IphoneRow.Line("createAccount.recovery.takeover", IphoneSentences.line(it), IphoneLineLook.ERROR)
            rows += IphoneRow.Line("createAccount.recovery.takeoverBody", IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY), IphoneLineLook.PLAIN)
        }
        val onlyMe = screen.whoCanRecover == WhoCanRecover.ONLY_ME
        rows += form.choice("createAccount.recovery.onlyMe", IphoneSentences.key(q.onlyMe), IphoneSentences.key(q.onlyMeDetail), onlyMe, enabled) {
            if (!onlyMe) actions.chooseOnlyMe(screen)
        }
        rows += form.choice("createAccount.recovery.operator", IphoneSentences.line(q.meOrOperator), IphoneSentences.key(q.meOrOperatorDetail), !onlyMe, enabled) {
            if (onlyMe) actions.reviewOperatorRecovery(screen)
        }
        return rows
    }

    /**
     * The server an invitation led to, which takes no new accounts, in the phone's order: the screen's headline as the
     * title; the line that says why, where the engine knows it; the server as the sign-in names it; a gap; the second
     * press that signs in there ([IphoneActions.signInWhereInvited]); the way out. The press asks for the screen at the
     * tap, is enabled only while the engine is not [busy] and is drawn busy while it is. The screen takes no input.
     */
    fun notTakingAccounts(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(notTakingAccountsRows(form, now, actions)) }

    private fun notTakingAccountsRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.NotTakingAccounts ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += mark("notTaking")
        rows += IphoneRow.Title("notTaking.title", IphoneSentences.line(screen.headline), false, false)
        screen.whyNot?.let { rows += IphoneRow.Line("notTaking.why", IphoneSentences.line(it), IphoneLineLook.PLAIN) }
        rows += instanceRows("notTaking", screen.instance)
        rows += IphoneRow.Gap("notTaking.instanceGap")
        rows += form.press("notTaking.signIn", IphoneText.of(CopyKey.SERVER_SIGN_IN), null, IphonePressStyle.SECOND, enabled, s.busy, emptyList()) { _, run ->
            actions.signInWhereInvited(screen) { run.done() }
        }
        rows += leave(form, "notTaking", enabled, actions)
        return rows
    }

    /**
     * The warning shown before the operator's recovery can be chosen, in the phone's order: the warning's title; where the
     * server's key changed unsigned, the takeover's title in the error look and the shared code's line of what it means;
     * each paragraph as a line; the tick that says the person understands, enabled only while the engine is not [busy];
     * a gap; the second press that keeps the account private ([IphoneActions.keepRecoveryPrivate]), enabled only while
     * the engine is not busy; the main press that turns the recovery on ([IphoneActions.acceptOperatorRecovery]), enabled
     * only while the tick is on and the engine is not busy, and never drawn busy. Each press asks for the screen at the
     * tap; the main press hands the tick as the form holds it at the tap, and with the tick off it asks nothing at all.
     * Turning the recovery on gives the operator a way into the account, so the tick lives in the form: it never outlives
     * the screen and journey it was set on. The phone draws no way back here and does not refuse the system's own, and
     * neither does the list. The screen takes no input.
     */
    fun recoveryWarning(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(recoveryWarningRows(form, now, actions)) }

    private fun recoveryWarningRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.RecoveryWarning ?: return emptyList()
        val enabled = !s.busy
        val warning = screen.warning
        val understand = "recoveryWarning.understand"
        val rows = ArrayList<IphoneRow>()
        rows += mark("recoveryWarning")
        rows += IphoneRow.Title("recoveryWarning.title", IphoneSentences.line(warning.title), false, false)
        warning.takeoverTitle?.let {
            rows += IphoneRow.Line("recoveryWarning.takeover", IphoneSentences.line(it), IphoneLineLook.ERROR)
            rows += IphoneRow.Line("recoveryWarning.takeoverBody", IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY), IphoneLineLook.PLAIN)
        }
        warning.paragraphs.forEachIndexed { i, p -> rows += IphoneRow.Line("recoveryWarning.p.$i", IphoneSentences.line(p), IphoneLineLook.PLAIN) }
        rows += form.tickRow(understand, IphoneSentences.key(warning.understand), enabled)
        rows += IphoneRow.Gap("recoveryWarning.gap")
        rows += form.press("recoveryWarning.keepPrivate", IphoneSentences.key(warning.keepPrivate), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.keepRecoveryPrivate(screen)
            run.done()
        }
        rows += form.press("recoveryWarning.turnOn", IphoneSentences.key(warning.turnOn), null, IphonePressStyle.MAIN, enabled && form.ticked(understand), false, emptyList()) { _, run ->
            // The tick as the form holds it at the tap: with it off, nothing is asked at all.
            val understood = form.ticked(understand)
            if (understood) actions.acceptOperatorRecovery(screen, understood)
            run.done()
        }
        return rows
    }

    /**
     * The Trust Gate, in the phone's order: the title; the origin exactly, as its own monospaced line (never the server's
     * name in its place); the punycode caution and the http caution where the prompt asks for them; the prompt's lines;
     * outside the device-link wording, the operator key's label and its short form in groups of four; a gap; then cancel
     * ([IphoneActions.declineTrustGate]) before confirm ([IphoneActions.confirmTrustGate]), each for the screen at the
     * tap. Both are enabled only while the engine is not [busy]; the confirm is drawn busy while it is. The screen takes
     * no input.
     *
     * The ids of the two presses carry the mark of what the list showed ([gateMark]), so that a tap kept from a list that
     * showed another gate, of this journey or another, finds no row of its id and asks nothing.
     */
    fun trustGate(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(trustGateRows(form, now, actions)) }

    private fun trustGateRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.TrustGate ?: return emptyList()
        val p = screen.prompt
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += trustGateBody("trustGate", p)
        val mark = gateMark(p, rows)
        rows += IphoneRow.Gap("trustGate.gap")
        rows += form.press("trustGate.cancel.$mark", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.declineTrustGate(screen)
            run.done()
        }
        rows += form.press("trustGate.confirm.$mark", trustGateConfirmLabel(p), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
            actions.confirmTrustGate(screen) { run.done() }
        }
        return rows
    }

    /**
     * The body of the Trust Gate for [p], each id under [prefix]: the title; the origin exactly, monospaced; the punycode
     * and the http cautions where the prompt asks for them; the prompt's lines; outside the device-link wording, the
     * operator key's label and its short form in groups of four.
     */
    internal fun trustGateBody(prefix: String, p: TrustGatePrompt): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$prefix.title", trustGateTitle(p), false, false)
        rows += IphoneRow.Line("$prefix.origin", IphoneText.Plain(originBreaks(p.origin)), IphoneLineLook.MONO)
        if (p.punycodeCaution) rows += IphoneRow.Line("$prefix.punycode", IphoneText.Plain(IphoneApproved.PUNYCODE_CAUTION), IphoneLineLook.ERROR)
        if (p.httpCaution) {
            rows += if (httpOnThisPhone(p.origin)) {
                IphoneRow.Line("$prefix.http", IphoneText.Plain(IphoneApproved.HTTP_LOOPBACK_CAUTION), IphoneLineLook.QUIET)
            } else {
                IphoneRow.Line("$prefix.http", IphoneSentences.placeholder(IphonePlaceholder.HTTP_OTHER_DEVICE_CAUTION), IphoneLineLook.ERROR)
            }
        }
        p.lines.forEachIndexed { i, line -> rows += IphoneRow.Line("$prefix.line.$i", IphoneSentences.line(line), IphoneLineLook.PLAIN) }
        if (p.wording != TrustGateWording.DEVICE_LINK) {
            rows += IphoneRow.Line("$prefix.keyLabel", IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_KEY), IphoneLineLook.QUIET)
            rows += IphoneRow.Line("$prefix.key", IphoneText.Plain(p.operatorKeyShort.chunked(4).joinToString(" ")), IphoneLineLook.MONO)
        }
        return rows
    }

    /** The gate's title: the prompt's own, or the approved one where it gives none (the `kind` change). */
    internal fun trustGateTitle(prompt: TrustGatePrompt): IphoneText =
        prompt.title?.let { IphoneText.of(it) } ?: IphoneText.Plain(IphoneApproved.GATE_TITLE_KIND_CHANGE)

    /** The confirm's label: the prompt's own, the approved one in the `kind`-change wording, or the placeholder. */
    internal fun trustGateConfirmLabel(prompt: TrustGatePrompt): IphoneText =
        prompt.confirmLabel?.let { IphoneText.of(it) }
            ?: if (prompt.wording == TrustGateWording.KIND_CHANGE) IphoneText.Plain(IphoneApproved.GATE_KIND_CHANGE_CONTINUE) else IphoneSentences.placeholder(IphonePlaceholder.TRUST_GATE_CONNECT)

    /**
     * Whether [origin] is plain http to this phone itself: after `http://` stands exactly `127.0.0.1`, alone or followed
     * by `:` and a port of digits, and nothing else. Anything else (a path, user information, `localhost`, another
     * host) gets the caution for another device.
     */
    private fun httpOnThisPhone(origin: String): Boolean {
        if (!origin.startsWith("http://")) return false
        val rest = origin.removePrefix("http://")
        if (rest == "127.0.0.1") return true
        val port = rest.removePrefix("127.0.0.1:")
        return port != rest && port.isNotEmpty() && port.all { it in '0'..'9' }
    }

    /**
     * A short mark of the gate [shown] stands for: the prompt's wording, its origin and the operator key's short form,
     * then the id and the text of each row as shown (the title, the origin, the cautions, the lines and the key). 64-bit
     * FNV-1a over the characters (each part, then a line break), written in base 36: the same on every platform.
     */
    internal fun gateMark(prompt: TrustGatePrompt, shown: List<IphoneRow>): String {
        val parts = arrayListOf(prompt.wording.name, prompt.origin, prompt.operatorKeyShort)
        for (row in shown) {
            parts += row.id
            parts += when (row) {
                is IphoneRow.Title -> row.text.shown()
                is IphoneRow.Line -> row.text.shown()
                else -> ""
            }
        }
        var hash = 0xcbf29ce484222325uL
        for (text in parts) {
            for (c in text + "\n") hash = (hash xor c.code.toULong()) * 0x100000001b3uL
        }
        return hash.toString(36)
    }

    /**
     * The address dialed served a genuine identity card made for another address, in the phone's order: the approved
     * title unless the screen gives its own sentence; the dialed address under its label (the one typed, or the one the
     * invite, the device link or the kit names) and the address the card names under its label, each whole and
     * monospaced; a gap; the screen's sentence where it gives one, else the approved line with both addresses; what to
     * do next where the opening says more (an invite, a device link); where the screen can recover there, the main press
     * that starts the kit's recovery again at the address the card names ([IphoneActions.recoverAtNamedAddress] for the
     * screen at the tap); the way out. The press is enabled only while the engine is not [busy], and drawn busy while it
     * is. The screen takes no input.
     *
     * The recover press's id carries the mark of what the list showed ([mismatchMark]), so that a tap kept from a list
     * that showed other addresses or another opening finds no row of its id and asks nothing.
     */
    fun addressMismatch(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(addressMismatchRows(form, now, actions)) }

    private fun addressMismatchRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.AddressMismatch ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        if (screen.sentence == null) rows += IphoneRow.Title("addressMismatch.title", IphoneText.Plain(IphoneApproved.CARD_OTHER_ADDRESS_TITLE), false, false)
        rows += IphoneRow.Line("addressMismatch.dialedLabel", IphoneSentences.placeholder(dialedAddressLabel(screen.opening)), IphoneLineLook.QUIET)
        rows += IphoneRow.Line("addressMismatch.dialed", IphoneText.Plain(originBreaks(screen.dialed)), IphoneLineLook.MONO)
        rows += IphoneRow.Line("addressMismatch.cardLabel", IphoneSentences.placeholder(IphonePlaceholder.ADDRESS_CARD_NAMES), IphoneLineLook.QUIET)
        rows += IphoneRow.Line("addressMismatch.card", IphoneText.Plain(originBreaks(screen.cardNames)), IphoneLineLook.MONO)
        rows += IphoneRow.Gap("addressMismatch.addressGap")
        rows += IphoneRow.Line("addressMismatch.line", addressMismatchLine(screen), IphoneLineLook.PLAIN)
        addressMismatchNext(screen)?.let { rows += IphoneRow.Line("addressMismatch.next", IphoneSentences.placeholder(it), IphoneLineLook.PLAIN) }
        if (screen.canRecoverThere) {
            rows += form.press("addressMismatch.recover.${mismatchMark(screen)}", IphoneSentences.placeholder(IphonePlaceholder.RECOVER_THERE), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                actions.recoverAtNamedAddress(screen) { run.done() }
            }
        }
        rows += leave(form, "addressMismatch", enabled, actions)
        return rows
    }

    /** What the dialed address was: the one typed, or the one the invite, the device link or the kit names. */
    private fun dialedAddressLabel(opening: AddressMismatchFor): IphonePlaceholder = when (opening) {
        AddressMismatchFor.TYPED_ADDRESS, AddressMismatchFor.TYPED_KIT -> IphonePlaceholder.ADDRESS_YOU_TYPED
        AddressMismatchFor.INVITE -> IphonePlaceholder.ADDRESS_THE_LINK_NAMES
        AddressMismatchFor.DEVICE_LINK -> IphonePlaceholder.ADDRESS_DEVICE_LINK_NAMES
        AddressMismatchFor.KIT -> IphonePlaceholder.ADDRESS_THE_KIT_NAMES
    }

    /** The screen's line: its own sentence where it gives one, else the approved one with the dialed address, then the card's. */
    private fun addressMismatchLine(screen: EntryScreen.AddressMismatch): IphoneText =
        screen.sentence?.let { IphoneText.of(it) } ?: IphoneText.approved(IphoneApproved.CARD_OTHER_ADDRESS_BODY, screen.dialed, screen.cardNames)

    /**
     * What to do next, by what was opened: none where the screen's own sentence covers it, or nothing more is said (a
     * typed address; a kit, which offers the recover press). An invite and a device link are never redirected.
     */
    private fun addressMismatchNext(screen: EntryScreen.AddressMismatch): IphonePlaceholder? = when {
        screen.sentence != null -> null
        screen.opening == AddressMismatchFor.INVITE -> IphonePlaceholder.ADDRESS_MISMATCH_INVITE
        screen.opening == AddressMismatchFor.DEVICE_LINK -> IphonePlaceholder.ADDRESS_MISMATCH_DEVICE_LINK
        else -> null
    }

    /**
     * A short mark of what the screen [screen] showed: the dialed address, the address the card names and the opening.
     * 64-bit FNV-1a over the characters (each part, then a line break), written in base 36: the same on every platform.
     */
    private fun mismatchMark(screen: EntryScreen.AddressMismatch): String {
        var hash = 0xcbf29ce484222325uL
        for (text in listOf(screen.dialed, screen.cardNames, screen.opening.name)) {
            for (c in text + "\n") hash = (hash xor c.code.toULong()) * 0x100000001b3uL
        }
        return hash.toString(36)
    }

    /** A break opportunity, written as a number so the source shows it. */
    private val BREAK_MARK: Char = Char(0x200B)

    /**
     * [origin] with a break opportunity before each `.` and `/` after its scheme, so that an origin too long for its line
     * breaks between its own parts rather than inside a word; what is read aloud is the same.
     */
    private fun originBreaks(origin: String): String {
        val scheme = origin.indexOf("://")
        val start = if (scheme < 0) 0 else scheme + 3
        val out = StringBuilder(origin.length + 8).append(origin, 0, start)
        for (i in start until origin.length) {
            val ch = origin[i]
            if (ch == '.' || ch == '/') out.append(BREAK_MARK)
            out.append(ch)
        }
        return out.toString()
    }

    /**
     * The app's mark, first of a signed-out screen's own rows, under the screen's own name: COMPACT on every screen that
     * carries it but the first screen, which takes FULL and draws its notices above it where any stands.
     */
    private fun mark(screen: String, size: IphoneMarkSize = IphoneMarkSize.COMPACT): IphoneRow.Mark = IphoneRow.Mark("$screen.mark", size = size)

    /** The phone's way out of a signed-out screen that can be left: a gap, then the quiet back. */
    private fun leave(form: IphoneForm, screen: String, enabled: Boolean, actions: IphoneActions): List<IphoneRow> = listOf(
        IphoneRow.Gap("$screen.gap"),
        form.back("$screen.back", IphoneText.ph(IphonePlaceholder.BACK), enabled) { actions.back() },
    )

    /** A second button that moves to another screen: a move awaits no answer, so its run ends at once. */
    private fun move(form: IphoneForm, id: String, key: CopyKey, enabled: Boolean, call: () -> Unit): IphoneRow.Press =
        form.press(id, IphoneText.of(key), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            call()
            run.done()
        }
}
