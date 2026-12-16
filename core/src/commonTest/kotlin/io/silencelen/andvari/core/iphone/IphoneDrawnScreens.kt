package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen
import kotlin.reflect.KClass
import kotlin.test.assertTrue

/** The prefix every row id of the open vault's list starts with. */
internal const val drawnVaultPrefix = "vault."

/**
 * The open vault's list, or the page of a device link, an opened link, a kit, a move or the links made from it, stands
 * for [snapshot] at [place]: the places where the not-drawn line no longer does.
 */
internal fun drawsOpenVault(place: Place, snapshot: AppSnapshot): Boolean =
    IphoneVaultRows.shows(place, snapshot) || IphoneDeviceLinkRows.shows(place, snapshot) || IphoneOpenedRows.shows(place, snapshot) ||
        IphoneKitRows.showsInVault(place, snapshot) || IphoneCompareRows.shows(place, snapshot) ||
            IphoneMoveRows.shows(place, snapshot) || IphoneLinksRows.shows(place, snapshot)

/** Every row of [list] but the frame's has an id of the open vault's list, and there is at least one. */
internal fun assertOpenVaultRows(list: IphoneRowList, scene: Any) {
    val ids = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.map { it.id }.filter { !it.startsWith("frame.") }
    assertTrue(ids.isNotEmpty() && ids.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $ids")
}

/**
 * The key a list of [place] on [snapshot] has: the key the screens' own rule gives, and for the open vault's list the
 * mark of the vault's opening taken from [list] itself (the number of an opening is the model's).
 */
internal fun keyWithVault(form: IphoneForm, place: Place, snapshot: AppSnapshot, list: IphoneRowList): String {
    val plain = IphoneScreenRows.keyOf(form, place, snapshot)
    // The kit with a vault open has the mark of the vault's opening, as the vault's other pages have.
    val kit = IphoneKitRows.showsInVault(place, snapshot)
    if (!drawsOpenVault(place, snapshot) && !kit) return plain
    val mark = when {
        kit -> "@vault"
        IphoneOpenedRows.shows(place, snapshot) -> "+opened"
        IphoneCompareRows.shows(place, snapshot) -> "+compare"
        IphoneMoveRows.shows(place, snapshot) -> "+move"
        IphoneDeviceLinkRows.shows(place, snapshot) -> "+deviceLink"
        else -> "@vault"
    }
    val at = list.screenKey.indexOf(mark)
    assertTrue(at >= 0 && list.screenKey.substring(0, at) == plain, "the open vault's key: ${list.screenKey}")
    return plain + list.screenKey.substring(at)
}

/**
 * The exact row ids of each entry screen whose list the tests pin whole, written out as plain text so that a change to a
 * screen's rows shows here once. A test that checks its own screen's rows more closely replaces that screen's entry.
 */
internal val drawnEntryIds: Map<KClass<*>, List<String>> = mapOf(
    EntryScreen.SignInChoice::class to listOf("signInChoice.mark", "signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
    EntryScreen.Forgot::class to listOf("forgot.mark", "forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
    EntryScreen.LinkRequired::class to listOf("linkRequired.mark", "linkRequired.title", "linkRequired.body", "linkRequired.gap", "linkRequired.link", "linkRequired.cancel"),
    EntryScreen.OwnServer::class to listOf("ownServer.mark", "ownServer.title", "ownServer.address", "ownServer.connect", "ownServer.gap", "ownServer.back"),
    EntryScreen.LinkDeviceEntry::class to listOf("linkEntry.mark", "linkEntry.title", "linkEntry.scan", "linkEntry.field", "linkEntry.continue", "linkEntry.gap", "linkEntry.back"),
)

/** The prefix every row id of each drawn entry screen starts with, for the screens whose ids are not pinned whole. */
internal val drawnEntryPrefixes: Map<KClass<*>, String> = mapOf(
    EntryScreen.FirstRun::class to "firstRun.",
    EntryScreen.SignInServer::class to "signInServer.",
    EntryScreen.OwnServer::class to "ownServer.",
    EntryScreen.SignIn::class to "signIn.",
    EntryScreen.CheckAccount::class to "checkAccount.",
    EntryScreen.TrustGate::class to "trustGate.",
    EntryScreen.Server::class to "server.",
    EntryScreen.ServerChanged::class to "serverChanged.",
    EntryScreen.AddressMismatch::class to "addressMismatch.",
    EntryScreen.JoinInvite::class to "joinInvite.",
    EntryScreen.SignUpEmail::class to "signUpEmail.",
    EntryScreen.SignUpCode::class to "signUpCode.",
    EntryScreen.CreateAccount::class to "createAccount.",
    EntryScreen.NotTakingAccounts::class to "notTaking.",
    EntryScreen.LinkDeviceWaiting::class to "linkWaiting.",
    EntryScreen.LinkDeviceEntry::class to "linkEntry.",
    EntryScreen.LinkDeviceCode::class to "linkCode.",
    EntryScreen.InviteEntry::class to "inviteEntry.",
    EntryScreen.KitEntry::class to "kitEntry.",
    EntryScreen.KitRecover::class to "kitRecover.",
    EntryScreen.Kit::class to "kit.",
    EntryScreen.ReplacePassword::class to "replacePassword.",
    EntryScreen.AskOperator::class to "askOperator.",
    EntryScreen.LinkDeviceEnded::class to "linkEnded.",
    EntryScreen.LinkDevicePassword::class to "linkPassword.",
    EntryScreen.RecoveryWarning::class to "recoveryWarning.",
    EntryScreen.OperatorHelp::class to "operatorHelp.",
    LockedScreen::class to "lock.",
)
