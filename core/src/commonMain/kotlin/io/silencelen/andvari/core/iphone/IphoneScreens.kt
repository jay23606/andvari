package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What changed of what an iPhone screen draws ([IphoneScreens]): each but [FORM] names one flow of the model's. */
enum class IphoneScreenPart {
    /** The engine's snapshot ([IphoneTrustModel.snapshots]); called only when the snapshot changed. */
    SNAPSHOT,
    SAID,
    WENT_WRONG,
    CONTENT,

    /** The state of the open vault's content ([IphoneTrustModel.contentState]): its items, its query, its sync. */
    CONTENT_STATE,

    /** The item whose own page is on show ([IphoneTrustModel.itemOnShow]). */
    ITEM,

    /** The second of the one-time code on the item's page ([IphoneTrustModel.codeBeat]): its code is read again. */
    CODE_BEAT,
    SAVED_SIGN_IN_UNREADABLE,
    KIT_COVERED,
    KIT_COVERED_BY_FAULT,
    KIT_IDLE_WARNING,
    KEEP_SCREEN_ON,
    KIT_REFUSAL,
    SIGN_IN_CODE_SPENT,
    REMOVE_HELD_ASKED,

    /** The sign-out's confirmation the model holds open ([IphoneTrustModel.signOutAskShown]). */
    SIGN_OUT_ASK,
    FORGET_UNKNOWN_ASKED,
    NAME_ASK,

    /** The second of a device link's page ([IphoneTrustModel.deviceLinkBeat]): its time left is read again. */
    DEVICE_LINK_BEAT,

    /** Whether a move asked from the move's page runs ([IphoneTrustModel.moveRunOut]): its end redraws the presses it drew off. */
    MOVE_RUN,

    /**
     * Whether andvari is the phone's AutoFill provider, as the phone last said it ([IphoneTrustModel.autofillProvider]),
     * or the round of the system's list of logins grew ([IphoneSystemLogins.Hold.round]): one flow holds both
     * ([IphoneTrustModel.autofillProviderAndRound]).
     */
    AUTOFILL_PROVIDER,

    /**
     * An ask of the phone's own AutoFill settings stands ([IphoneTrustModel.autofillSettingsAsked]): Swift takes it from
     * the model ([IphoneTrustModel.takeAutofillSettingsAsk]) and makes the phone's call.
     */
    AUTOFILL_SETTINGS_ASK,

    /**
     * The question before forgetting the server on show ([IphoneTrustModel.forgetServerAsked]): opened, closed, or its
     * check replaced at a drawing, so that the lines a new hold counts for are drawn as it starts.
     */
    FORGET_SERVER_ASK,

    /** The question before forgetting the server at a move's new address ([IphoneTrustModel.forgetOtherServerAsked]), as [FORGET_SERVER_ASK]. */
    FORGET_OTHER_SERVER_ASK,

    /** The second of the Links page ([IphoneTrustModel.linksBeat]): the time each link still lives is read again. */
    LINKS_BEAT,

    /**
     * Whether the lock screen's quick unlock is awaited ([IphoneTrustModel.lockQuickRunning]): its start and its end
     * redraw the press it draws off, also for an ask the model made by itself, which no press of the form ends.
     */
    LOCK_QUICK,

    /**
     * The sign of Settings' last copy ([IphoneTrustModel.settingsCopied]): its start and its end draw Settings again, so
     * that the account ID's check and the line of its copy stand and go as an item field's do.
     */
    SETTINGS_COPIED,

    /**
     * The sign of the Password health page's last copy ([IphoneTrustModel.healthCopiedSign]): its start and its end draw
     * the page again, so that the check run's copied word and the line of its copy stand and go as an item field's do.
     */
    HEALTH_COPIED,

    /** The part of the Password health page on show ([IphoneTrustModel.healthTab]): a tab chosen, or Passwords again. */
    HEALTH_TAB,

    /**
     * The form of the list on show changed (a tick, a pick, an echoed text, a reset number, a press that became busy or
     * free, a line the form says): the list is read again, and the model's snapshot is as it was. It names no flow of
     * the model's.
     */
    FORM,
}

/** The model's flows a Swift screen draws, each with the part it is: every part but [IphoneScreenPart.FORM]. */
internal fun watchedOf(model: IphoneTrustModel): List<Pair<IphoneScreenPart, StateFlow<*>>> = listOf(
    IphoneScreenPart.SNAPSHOT to model.snapshots,
    IphoneScreenPart.SAID to model.said,
    IphoneScreenPart.WENT_WRONG to model.wentWrong,
    IphoneScreenPart.CONTENT to model.content,
    IphoneScreenPart.CONTENT_STATE to model.contentState,
    IphoneScreenPart.ITEM to model.itemOnShow,
    IphoneScreenPart.CODE_BEAT to model.codeBeat,
    IphoneScreenPart.SAVED_SIGN_IN_UNREADABLE to model.savedSignInUnreadable,
    IphoneScreenPart.KIT_COVERED to model.kitCovered,
    IphoneScreenPart.KIT_COVERED_BY_FAULT to model.kitCoveredByFault,
    IphoneScreenPart.KIT_IDLE_WARNING to model.kitIdleWarning,
    IphoneScreenPart.KEEP_SCREEN_ON to model.keepScreenOn,
    IphoneScreenPart.KIT_REFUSAL to model.kitRefusal,
    IphoneScreenPart.SIGN_IN_CODE_SPENT to model.signInCodeSpent,
    IphoneScreenPart.REMOVE_HELD_ASKED to model.removeHeldAsked,
    IphoneScreenPart.SIGN_OUT_ASK to model.signOutAskShown,
    IphoneScreenPart.FORGET_UNKNOWN_ASKED to model.forgetUnknownAsked,
    IphoneScreenPart.NAME_ASK to model.nameAsk,
    IphoneScreenPart.DEVICE_LINK_BEAT to model.deviceLinkBeat,
    IphoneScreenPart.MOVE_RUN to model.moveRunOut,
    IphoneScreenPart.AUTOFILL_PROVIDER to model.autofillProviderAndRound,
    IphoneScreenPart.AUTOFILL_SETTINGS_ASK to model.autofillSettingsAsked,
    IphoneScreenPart.FORGET_SERVER_ASK to model.forgetServerAsked,
    IphoneScreenPart.FORGET_OTHER_SERVER_ASK to model.forgetOtherServerAsked,
    IphoneScreenPart.LINKS_BEAT to model.linksBeat,
    IphoneScreenPart.LOCK_QUICK to model.lockQuickRunning,
    IphoneScreenPart.SETTINGS_COPIED to model.settingsCopied,
    IphoneScreenPart.HEALTH_COPIED to model.healthCopiedSign,
    IphoneScreenPart.HEALTH_TAB to model.healthTab,
)

/**
 * What Swift reads of the iPhone's screen model: one watcher over [model] that calls [onChange] once for each change of
 * anything a Swift screen draws ([IphoneScreenPart]), and never without a change: a change of one of the model's flows
 * as that flow's part, a change of a form of the rows as [IphoneScreenPart.FORM]. It runs on the scope the model was
 * built on, so that a snapshot is handed only after the model's own subscription has followed it; it ends with [close],
 * which ends the model too, and nothing is called after it. A throw in [onChange] is contained as the model contains a
 * fault: said once above the screen ([IphoneTrustModel.fault]), never thrown into the scope.
 *
 * Drawing stays Swift's: the watcher hands the change, and Swift draws and calls [IphoneTrustModel.onSnapshot] with the
 * snapshot it drew, also while the app is away.
 */
class IphoneScreens internal constructor(
    val model: IphoneTrustModel,
    scope: CoroutineScope,
    private val onChange: (IphoneScreenPart) -> Unit,
    internal val watched: List<Pair<IphoneScreenPart, StateFlow<*>>> = watchedOf(model),
    /** The list of the screen on show, built over the form it is given ([IphoneScreenRows.of]). */
    private val screenOf: (IphoneForm, IphoneTrustModel, Place, AppSnapshot, IphoneActions, () -> AppSnapshot) -> IphoneRowList = IphoneScreenRows::of,
    /** The gallery's pages, built over the form it is given ([IphoneGallery.page]). */
    galleryOf: (IphoneForm) -> (Int) -> IphoneRowList = { IphoneGallery(it)::page },
) {
    /** What a Swift screen calls on the model: its plain methods and typed parts ([IphoneActions]). */
    val actions: IphoneActions = IphoneActions(model)

    private var closed = false

    /** The model's line this watcher said for a throw of [onChange], while it is on show: said once. */
    private var faultSaid: WentWrong? = null

    /** The fault of a throw is being said: a call it causes, and throws again, says nothing more. */
    private var sayingFault = false

    private val watching: Job

    init {
        // The values as they stand now: only a change from them is a call. Launched after the model's own subscription,
        // on its scope, so a new snapshot reaches the model first.
        val now = watched.map { it.second.value }
        watching = scope.launch {
            val watcher = this
            watched.forEachIndexed { i, (part, flow) ->
                launch {
                    var last = now[i]
                    flow.collect { v ->
                        // The model ended by its own close too: the watcher ends with it and calls nothing more.
                        if (model.isClosed) {
                            closed = true
                            watcher.cancel()
                        } else if (v != last) {
                            last = v
                            call(part)
                        }
                    }
                }
            }
        }
    }

    private fun call(part: IphoneScreenPart) {
        if (closed) return
        try {
            onChange(part)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // The lock is said by the model as the lock; anything else is a fault, said once while it is on show.
            if (!Contained.isFault(t) || sayingFault) return
            val said = faultSaid
            if (said != null && model.wentWrong.value === said) return
            sayingFault = true
            try {
                model.fault(null)
                faultSaid = model.wentWrong.value
            } finally {
                sayingFault = false
            }
        }
    }

    // ---- the screen as rows ([IphoneRowList]) ----

    /**
     * What the screen's rows keep beside typed text ([IphoneForm]): a change of it calls [onChange] as
     * [IphoneScreenPart.FORM], which names no flow of the model's, so that Swift asks for the rows again and the model's
     * snapshot is left as it was. A tap of it also holds its key against the model's screen now, so that a tap pressed
     * after the screen moved, before Swift read the new list, does nothing. The key tells the journey of an entry screen
     * apart too ([IphoneScreenRows.keyOf]), so that a tap kept from one server's screen does nothing on another's.
     */
    internal val form = IphoneForm(model, { keyNow() }, { shown = it }) { formChanged() }

    /**
     * A change of [form]: a search typed into the open vault's list reaches the engine at once
     * ([IphoneVaultRows.search]), while that list is the screen on show; then the change is told as
     * [IphoneScreenPart.FORM]. A throw of the engine is said as a list's failed build says it, never thrown to Swift.
     */
    private fun formChanged() {
        try {
            if (form.key == keyNow()) IphoneVaultRows.search(form, model)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (Overtaken.isLock(t)) model.sayLockOvertook() else model.fault(null)
        }
        call(IphoneScreenPart.FORM)
    }

    /** The key of the screen on show now, for [form]. */
    private fun keyNow(): String {
        val s = model.snapshots.value
        return IphoneScreenRows.keyOf(form, model.placeOf(s), s, model)
    }

    /**
     * The gallery's own form: reading the gallery leaves [form] as it is, and reading [rows] leaves this one. A change
     * of it is told as [IphoneScreenPart.FORM] too.
     */
    internal val galleryForm = IphoneForm(model, null, { shown = it }) { call(IphoneScreenPart.FORM) }

    /** The form whose list was read last: the one [tick] and [typed] reach. */
    private var shown: IphoneForm = form

    private val galleryPage: (Int) -> IphoneRowList = galleryOf(galleryForm)

    /**
     * The screen on show, as rows. Reading it asks the engine nothing but once, when a list handed out holds the
     * quick-unlock question in front of the vault for the first time: the model then marks it as shown
     * ([IphoneTrustModel.quickFrontHanded]). It never throws: a build that throws reads as one line ([drawFailed]).
     */
    val rows: IphoneRowList get() {
        val s = model.snapshots.value
        val place = model.placeOf(s)
        val list = drawn(form, { IphoneScreenRows.keyOf(form, place, s, model) }) { screenOf(form, model, place, s, actions) { model.snapshots.value } }
        try {
            model.quickFrontHanded(list.rows)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            model.fault(null)
        }
        return list
    }

    /** Each form with the key of the screen whose failed build was said, until a read of that form builds again. */
    private val failedSaid = HashMap<IphoneForm, String>()

    /**
     * [read] of a list of [of], contained: Swift's reads of the rows are not marked as throwing, so a throw that left
     * them would end the app. A cancellation leaves as it leaves a tap's build; anything else reads as [drawFailed].
     */
    private inline fun drawn(of: IphoneForm, key: () -> String, read: () -> IphoneRowList): IphoneRowList {
        val list = try {
            read()
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            return drawFailed(of, key(), t)
        }
        failedSaid.remove(of)
        return list
    }

    /**
     * The list under [key] of a screen whose build threw [t]: one line that says it could not be drawn, and nothing to
     * tap, read through [of] so that a tap kept from the list before acts no more. [t] is said as a tap's build says it
     * (the lock as the lock, anything else as a fault), once for the screen while its build keeps throwing: each thing
     * said is a change, and a change makes Swift read the rows again, so saying it at each read would never end. The
     * next read builds anew.
     *
     * Read from inside a build of [of] (a read inside the screen's own build, or inside a tap's), the form refuses even
     * this list: [t] is then left to that build, whose own containment says it.
     */
    private fun drawFailed(of: IphoneForm, key: String, t: Throwable): IphoneRowList {
        val list = try {
            of.list(key, false, false, false) {
                listOf(IphoneRow.Line("drawFailed.$key", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_DRAW_FAILED), IphoneLineLook.QUIET))
            }
        } catch (busy: IllegalStateException) {
            throw t
        }
        if (failedSaid[of] != key) {
            failedSaid[of] = key
            if (Overtaken.isLock(t)) model.sayLockOvertook() else model.fault(null)
        }
        return list
    }

    /**
     * For the shared code's own tests: a [IphoneRow.Tick] of the newest list was ticked or cleared; another id changes
     * nothing. Swift ticks through the row's [IphoneRow.Tick.tap].
     */
    internal fun tick(id: String, on: Boolean) = shown.tick(id, on)

    /**
     * For the shared code's own tests: the text of an echoed [IphoneRow.Input] of the newest list changed. Any other id
     * (a secret kind above all) changes nothing and is kept nowhere. Swift hands the text to the row's [IphoneRow.Input.tap].
     */
    internal fun typed(id: String, text: String) = shown.typed(id, text)

    /** How many pages the gallery of rows has. */
    val galleryPages: Int get() = IphoneGallery.PAGES

    /**
     * One page of the gallery of rows: every kind of row and every behaviour; a page out of range is the nearest one. It
     * never throws: a build that throws reads as one line, as [rows] does.
     */
    fun gallery(page: Int): IphoneRowList = drawn(galleryForm, { galleryForm.key ?: GALLERY_KEY }) { galleryPage(page) }

    private companion object {
        /** The key of a gallery page whose build threw before the gallery's form took the page's own key. */
        const val GALLERY_KEY = "gallery"
    }

    /** The end of the model and of this watcher: nothing is called after it. */
    fun close() {
        if (closed) return
        closed = true
        watching.cancel()
        model.close()
    }
}
