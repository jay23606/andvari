package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen

/**
 * The rows of the screen on show ([IphoneScreens.rows]). A screen whose rows are built gets them ([IphoneEntryRows]);
 * every other place gets one line that says it is not drawn yet, under an id that holds the screen's class, so that the
 * Swift view and its tests can walk every screen.
 */
internal object IphoneScreenRows {
    /** The phase and the kind of screen, not the screen object: two objects of one class are one screen. */
    fun keyOf(place: Place): String = place.phase.name + ":" + nameOf(place)

    /**
     * The key of [place] on [snapshot] for [form]: an entry screen of a journey adds the mark [IphoneForm.journeyMark]
     * gives that journey, so that two journeys are never one key, whatever their class, while one journey keeps its key
     * whatever object its screen is published as; a screen of no journey keeps the key of its phase and class. The
     * check of a recovered account at its second step adds a mark of that step, so that a press kept from the first
     * step's list never acts on the second ([IphoneCheckAccountRows]). Nothing of it is made from text a server or a
     * link sent.
     *
     * The open vault's list ([IphoneVaultRows]) adds the number of the vault's opening [model] counts, so that nothing
     * the form keeps for one opening (a search typed, a press) is read or acts in the next; without [model] it has none.
     * The page of a device link ([IphoneDeviceLinkRows]) adds the number [model] gives that link, so that no press kept
     * from one link acts in the next. The page of a comparison of codes ([IphoneCompareRows]) adds the number [model]
     * gives that opening, so that no press kept from one comparison acts in another. The page of a move of everything
     * ([IphoneMoveRows]) adds the number [model] gives that opening of the page, so that nothing the form keeps for one
     * opening (a name typed, a tick) is read in the next.
     */
    fun keyOf(form: IphoneForm, place: Place, snapshot: AppSnapshot, model: IphoneTrustModel? = null): String {
        val checkEntry = snapshot.entry as? EntryScreen.CheckAccount
        val step = if (place.screen == EntryScreen.CheckAccount::class && checkEntry?.confirming == true) "+confirming" else ""
        val vault = when {
            model == null -> ""
            // The kit with the vault open stands in front of the vault's other pages: it has the vault opening's mark too.
            IphoneKitRows.showsInVault(place, snapshot) -> IphoneVaultRows.keyMark(model)
            IphoneOpenedRows.shows(place, snapshot) -> IphoneOpenedRows.keyMark(model, snapshot)
            IphoneCompareRows.shows(place, snapshot) -> IphoneCompareRows.keyMark(model, snapshot)
            IphoneMoveRows.shows(place, snapshot) -> IphoneMoveRows.keyMark(model)
            // The links' page keeps the vault opening's mark: no press kept from one opening acts in the next.
            IphoneLinksRows.shows(place, snapshot) -> IphoneVaultRows.keyMark(model)
            IphoneVaultRows.shows(place, snapshot) -> IphoneVaultRows.keyMark(model)
            // The page of the people stands over the Sharing page of the same opening: it keeps the opening's mark.
            IphonePeopleRows.shows(place, snapshot, model) -> IphoneVaultRows.keyMark(model)
            IphoneDeviceLinkRows.shows(place, snapshot) -> IphoneDeviceLinkRows.keyMark(model, snapshot)
            else -> ""
        }
        val mark = form.journeyMark(snapshot.entry?.journey) ?: return keyOf(place) + step + vault
        return keyOf(place) + "#" + mark + step + vault
    }

    private fun nameOf(place: Place): String = place.screen?.simpleName ?: "none"

    /**
     * The list for [place], the place of [snapshot]: its taps call [actions], with the screen object of the snapshot
     * [now] gives when the list is built (at the read, and again at a tap). Every list, the not-drawn one too, has the
     * rows above every screen ([IphoneFrameRows]) in front of its own, built inside the list's build.
     */
    fun of(form: IphoneForm, model: IphoneTrustModel, place: Place, snapshot: AppSnapshot, actions: IphoneActions, now: () -> AppSnapshot): IphoneRowList {
        val entry = snapshot.entry
        val key = keyOf(form, place, snapshot, model)
        val framed: (List<IphoneRow>) -> List<IphoneRow> = { own -> IphoneFrameRows.inFront(form, model, now, actions, own) }
        // A page another builder draws over the open vault while Settings stands under it is drawn inside Settings' sheet.
        val frame = IphoneVaultRows.inSettings(form, model, place, snapshot, now, actions, framed)
        return when {
            place.screen == EntryScreen.FirstRun::class && entry is EntryScreen.FirstRun ->
                IphoneEntryRows.firstRun(form, key, now, actions, frame)
            place.screen == EntryScreen.SignInChoice::class && entry is EntryScreen.SignInChoice ->
                IphoneEntryRows.signInChoice(form, key, now, actions, frame)
            place.screen == EntryScreen.Forgot::class && entry is EntryScreen.Forgot ->
                IphoneEntryRows.forgot(form, key, now, actions, frame)
            place.screen == EntryScreen.SignInServer::class && entry is EntryScreen.SignInServer ->
                IphoneEntryRows.signInServer(form, key, now, actions, frame)
            place.screen == EntryScreen.OwnServer::class && entry is EntryScreen.OwnServer ->
                IphoneEntryRows.ownServer(form, key, now, actions, frame)
            place.screen == EntryScreen.SignIn::class && entry is EntryScreen.SignIn ->
                IphoneEntryRows.signIn(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkRequired::class && entry is EntryScreen.LinkRequired ->
                IphoneEntryRows.linkRequired(form, key, now, actions, frame)
            place.screen == EntryScreen.Server::class && entry is EntryScreen.Server ->
                IphoneEntryRows.server(form, key, now, actions, frame)
            place.screen == EntryScreen.TrustGate::class && entry is EntryScreen.TrustGate ->
                IphoneEntryRows.trustGate(form, key, now, actions, frame)
            place.screen == EntryScreen.AddressMismatch::class && entry is EntryScreen.AddressMismatch ->
                IphoneEntryRows.addressMismatch(form, key, now, actions, frame)
            place.screen == EntryScreen.JoinInvite::class && entry is EntryScreen.JoinInvite ->
                IphoneEntryRows.joinInvite(form, key, now, actions, frame)
            place.screen == EntryScreen.NotTakingAccounts::class && entry is EntryScreen.NotTakingAccounts ->
                IphoneEntryRows.notTakingAccounts(form, key, now, actions, frame)
            place.screen == EntryScreen.ServerChanged::class && entry is EntryScreen.ServerChanged ->
                IphoneServerRows.serverChanged(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkDeviceEntry::class && entry is EntryScreen.LinkDeviceEntry ->
                IphoneEntryRows.linkEntry(form, key, now, actions, frame)
            place.screen == EntryScreen.CheckAccount::class && entry is EntryScreen.CheckAccount ->
                IphoneCheckAccountRows.checkAccount(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkDeviceWaiting::class && entry is EntryScreen.LinkDeviceWaiting ->
                IphoneEntryRows.linkWaiting(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkDeviceCode::class && entry is EntryScreen.LinkDeviceCode ->
                IphoneEntryRows.linkCode(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkDevicePassword::class && entry is EntryScreen.LinkDevicePassword ->
                IphoneEntryRows.linkPassword(form, key, now, actions, frame)
            place.screen == EntryScreen.LinkDeviceEnded::class && entry is EntryScreen.LinkDeviceEnded ->
                IphoneEntryRows.linkEnded(form, key, now, actions, frame)
            place.screen == EntryScreen.InviteEntry::class && entry is EntryScreen.InviteEntry ->
                IphoneEntryRows.inviteEntry(form, key, now, actions, frame)
            place.screen == EntryScreen.KitEntry::class && entry is EntryScreen.KitEntry ->
                IphoneEntryRows.kitEntry(form, key, now, actions, frame)
            place.screen == EntryScreen.KitRecover::class && entry is EntryScreen.KitRecover ->
                IphoneEntryRows.kitRecover(form, key, now, actions, frame)
            place.screen == EntryScreen.ReplacePassword::class && entry is EntryScreen.ReplacePassword ->
                IphoneEntryRows.replacePassword(form, key, now, actions, frame)
            place.screen == EntryScreen.AskOperator::class && entry is EntryScreen.AskOperator ->
                IphoneEntryRows.askOperator(form, key, now, actions, frame)
            place.screen == EntryScreen.SignUpEmail::class && entry is EntryScreen.SignUpEmail ->
                IphoneEntryRows.signUpEmail(form, key, now, actions, frame)
            place.screen == EntryScreen.SignUpCode::class && entry is EntryScreen.SignUpCode ->
                IphoneEntryRows.signUpCode(form, key, now, actions, frame)
            place.screen == EntryScreen.CreateAccount::class && entry is EntryScreen.CreateAccount ->
                IphoneEntryRows.createAccount(form, key, now, actions, frame)
            place.screen == EntryScreen.RecoveryWarning::class && entry is EntryScreen.RecoveryWarning ->
                IphoneEntryRows.recoveryWarning(form, key, now, actions, frame)
            place.screen == EntryScreen.OperatorHelp::class && entry is EntryScreen.OperatorHelp ->
                IphoneEntryRows.operatorHelp(form, key, now, actions, frame)
            place.phase == AppPhase.LOCKED && place.screen == LockedScreen::class && snapshot.locked != null ->
                IphoneLockRows.locked(form, model, key, now, actions, frame)
            place.screen == EntryScreen.Kit::class && entry is EntryScreen.Kit ->
                IphoneKitRows.entry(form, model, key, now, actions, frame)
            IphoneKitRows.showsInVault(place, snapshot) ->
                IphoneKitRows.vault(form, model, key, now, actions, frame)
            IphoneDeviceLinkRows.shows(place, snapshot) ->
                IphoneDeviceLinkRows.page(form, model, key, now, actions, frame)
            IphoneOpenedRows.shows(place, snapshot) ->
                IphoneOpenedRows.page(form, model, key, now, actions, frame)
            IphoneCompareRows.shows(place, snapshot) ->
                IphoneCompareRows.page(form, model, key, now, actions, frame)
            IphoneMoveRows.shows(place, snapshot) ->
                IphoneMoveRows.page(form, model, key, now, actions, frame)
            IphoneLinksRows.shows(place, snapshot) ->
                IphoneLinksRows.page(form, model, key, now, actions, frame)
            IphoneVaultRows.shows(place, snapshot) ->
                IphoneVaultRows.open(form, model, key, now, actions, frame)
            IphonePeopleRows.shows(place, snapshot, model) ->
                IphonePeopleRows.page(form, key, now, actions, frame)
            else -> notDrawn(form, place, frame, key)
        }
    }

    /**
     * The list of a screen whose rows are not built yet, under [key]; [frame] puts the rows above every screen in front.
     * Its line's id holds the screen's class, never the mark of a journey.
     */
    fun notDrawn(form: IphoneForm, place: Place, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }, key: String = keyOf(place)): IphoneRowList =
        form.list(key, false, false, false) {
            frame(listOf(IphoneRow.Line("notDrawn." + nameOf(place), IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)))
        }
}
