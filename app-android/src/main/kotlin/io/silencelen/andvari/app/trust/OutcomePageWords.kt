package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AskOperatorResult
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.VaultUnlockResult

/**
 * The words of the outcomes that the shared code gives no sentence for, each as the wording page holds it (written
 * by the wording tool, never retyped). [OutcomeWords] says these; an outcome that is not here and not in
 * [OutcomeWords.saysNothing] keeps its own placeholder.
 */
internal object OutcomePageWords {
    val words: Map<Enum<*>, String> = mapOf(
        QuickEnrolResult.NOT_AVAILABLE to "This device has no fingerprint or face unlock that andvari can use. A screen lock code isn't enough.",
        QuickUnlockResult.USE_PASSWORD to "Enter your master password. Quick unlock needs it this time.",
        QuickUnlockResult.TURNED_OFF to "Quick unlock is off because the fingerprints or face on this device changed. You can turn it back on in Settings.",
        QuickUnlockResult.SERVER_BLOCKED to "andvari can't use what this device has saved about this server, so it didn't open your vault. Nothing was sent.",
        QuickUnlockResult.IDENTITY_FAULT to "andvari couldn't confirm your account's security details, so it turned off quick unlock on this device. Unlock with your master password. If that fails too, ask the server's admin what changed.",
        VaultUnlockResult.WRONG_PASSWORD to "That master password isn't right.",
        VaultUnlockResult.SERVER_BLOCKED to "andvari can't use what this device has saved about this server, so it didn't open your vault. Nothing was sent.",
        VaultUnlockResult.IDENTITY_FAULT to "andvari couldn't confirm your account's security details with this server, so it didn't open your vault and changed nothing. The server may be misbehaving: ask the server's admin what changed.",
        TwoStepResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        TwoStepResult.WRONG_CODE to "That code didn't work. A code works only once: wait for the next one and try again.",
        TwoStepResult.NOT_PENDING to "Two-step sign-in changed in the meantime. This screen now shows where it stands.",
        PasswordChangeResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        PasswordChangeResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        PasswordChangeResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE to "Your master password is changed, but andvari on this device couldn't switch to it. Here, your previous master password still opens andvari. Everywhere else, use the new one.",
        RecoveryChangeResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        RecoveryChangeResult.NOT_TICKED to "Tick the box to show you understand, then try again.",
        RecoveryChangeResult.OPERATOR_RECOVERY_UNAVAILABLE to "This server doesn't offer admin recovery.",
        RecoveryChangeResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        DeletionResult.EMAIL_MISMATCH to "That isn't this account's email address.",
        DeletionResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        DeletionResult.CODE_NEEDED to "Enter the code from your authenticator app.",
        DeletionResult.WRONG_CODE to "That code isn't right.",
        DeletionResult.STILL_CHANGING to "Your shared vaults kept changing, so nothing was deleted. Try again.",
        DeletionResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        ProofResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        ProofResult.BIOMETRICS_NOT_USED to "Enter your master password instead.",
        ProofResult.CHANGED_ELSEWHERE to "Your master password was changed on another device. Sign in again with the new one.",
        ProofResult.NOT_POSSIBLE to "That device is already signed out, or it's this one.",
        InviteResult.NOT_AN_INVITE to "This isn't an andvari invite link.",
        InviteResult.EXPIRED to "This invite has expired. Ask the person who sent it for a new one.",
        InviteResult.ALREADY_USED to "Someone has already used this invite. Ask the person who sent it for a new one.",
        InviteResult.NOT_FOUND to "This invite doesn't work anymore. Ask the person who sent it for a new one.",
        InviteResult.OWN_LINK to "This is an invite you made. Send it to the person you want to connect with.",
        InviteResult.DOES_NOT_CHECK_OUT to "This invite didn't check out, so andvari didn't use it. Ask the person who sent it for a new one.",
        InviteResult.OTHER_ADDRESS to "This invite doesn't match its server, so andvari didn't use it and sent nothing. Ask the sender for a new one.",
        InviteResult.IDENTITY_CONFLICT to "andvari stopped using this server on this device because it couldn't verify the server. Nothing was sent. Settings shows what to do.",
        InviteResult.SETUP_ALREADY_DONE to "This server is already set up, so this setup link can't be used.",
        InviteResult.NOT_USABLE_SIGNED_IN to "This link creates a new account on a server you're already signed in to. andvari didn't use the link, so it still works for whoever it was meant for.",
        ServerResult.NOT_SET_UP_YET to "This server isn't set up yet, so andvari can't connect to it. Ask the person who runs it.",
        ServerResult.IDENTITY_CONFLICT to "andvari stopped using this server on this device because it couldn't verify the server. Nothing was sent. Settings shows what to do.",
        ServerResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        ServerResult.OTHER_ADDRESS to "This invite doesn't match its server, so andvari didn't use it and sent nothing. Ask the sender for a new one.",
        ServerResult.NO_OPERATOR_RECOVERY to "This server doesn't offer help from its admin. Your recovery kit is the only way back into your account.",
        ServerResult.SETUP_LINK_NOT_USABLE to "This setup link can't be used, maybe because it expired or was used already. Make a new one on the server.",
        ServerResult.SETUP_ALREADY_DONE to "This server already has an admin account, so this setup link can't be used.",
        ServerResult.WRONG_PASSWORD to "That master password isn't right. Nothing was changed.",
        SignUpStartResult.INVALID_EMAIL to "That doesn't look like an email address.",
        SignUpStartResult.EMAIL_DOMAIN_NOT_ACCEPTED to "This server doesn't take sign-ups from addresses at that email domain.",
        SignUpStartResult.AGE_CONFIRMATION_NEEDED to "To create an account, confirm that you are 13 or older.",
        SignUpStartResult.SIGNUP_CLOSED to "This server isn't taking new accounts right now.",
        SignUpStartResult.SIGNUP_FULL to "Sign-up is full right now.",
        CodeResult.WRONG_CODE to "That code didn't work. Check it, or send a new one. Codes last 15 minutes.",
        CreateAccountResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        CreateAccountResult.INVALID_EMAIL to "That doesn't look like an email address.",
        CreateAccountResult.EMAIL_TAKEN to "An account with this email address already exists. Sign in instead.",
        CreateAccountResult.EMAIL_NOT_THE_LINKS to "This invitation is for a different email address. Use the address it was sent to.",
        CreateAccountResult.AGE_CONFIRMATION_NEEDED to "To create an account, confirm that you are 13 or older.",
        CreateAccountResult.SIGNUP_CLOSED to "This server isn't taking new accounts right now.",
        CreateAccountResult.SIGNUP_FULL to "Sign-up is full right now.",
        CreateAccountResult.DAILY_LIMIT to "This server has taken all the new accounts it can for today. Try again tomorrow.",
        CreateAccountResult.VERIFICATION_EXPIRED to "Your email check expired before the account was made (it lasts 30 minutes). Start again.",
        CreateAccountResult.LINK_GONE to "Your account wasn't made because the invitation stopped working. Ask for a new one.",
        CreateAccountResult.SERVER_NOT_SET_UP to "This server isn't set up yet, so it can't take accounts. Ask the person who runs it.",
        CreateAccountResult.SETUP_ALREADY_DONE to "This server already has an admin account, so this setup link can't be used.",
        CreateAccountResult.OPERATOR_RECOVERY_UNAVAILABLE to "This server doesn't offer admin recovery. Choose Only me and try again.",
        CreateAccountResult.MAY_EXIST to "The server didn't answer, so andvari can't tell whether your account was made. Try signing in with the email address and master password you just chose.",
        SignInAnswer.CODE_NEEDED to "Enter the code from your authenticator app.",
        SignInAnswer.WRONG to "The email address, master password or code isn't right. Check them and try again.",
        SignInAnswer.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        DeviceLinkScanResult.NOT_A_DEVICE_LINK to "This isn't a device link. On your other device, open Settings → Your devices → Add a device, and scan the code it shows.",
        DeviceLinkScanResult.IDENTITY_CONFLICT to "andvari stopped using this server on this device because it couldn't verify the server. Nothing was sent. Settings shows what to do.",
        DeviceLinkScanResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        LinkPasswordResult.CODE_NEEDED to "Enter the code from your authenticator app.",
        LinkPasswordResult.WRONG to "The email address, master password or code isn't right. Check them and try again.",
        LinkPasswordResult.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        KitScanResult.NOT_A_KIT to "This isn't a recovery kit. Scan the QR code on your kit, or type its 11 groups.",
        KitScanResult.INVALID_EMAIL to "That doesn't look like an email address.",
        KitScanResult.IDENTITY_CONFLICT to "andvari stopped using this server on this device because it couldn't verify the server. Nothing was sent. Settings shows what to do.",
        KitScanResult.CARD_NOT_ACCEPTED to "andvari couldn't confirm this server is genuine, so it didn't connect. Nothing of yours was sent.",
        KitRecoverResult.KIT_NOT_ACCEPTED to "This kit doesn't open an account on this server. It may be for another account, or a newer kit may have replaced it.",
        KitRecoverResult.OPERATOR_NEEDS_COMPUTER to "This is the server's admin account. It can only be used in the andvari desktop app or in andvari-cli, so andvari doesn't keep it on this phone.",
        ReplacePasswordResult.WEAK_PASSWORD to "This master password is too weak. Choose a longer one.",
        ReplacePasswordResult.TOO_LATE to "This recovery took too long, or was already used. Start again.",
        ReplacePasswordResult.ACCOUNT_DISABLED to "This account is turned off on this server, so it can't be recovered yet. Ask the server's admin to turn it on again.",
        ReplacePasswordResult.MAY_HAVE_WORKED to "The server didn't answer, so andvari can't tell whether your new master password was set. Try signing in with the new one: if it was set, your old master password and kit no longer work.",
        ReplacePasswordResult.OPERATOR_NEEDS_COMPUTER to "Your new master password is set, and your old recovery kit no longer works. This is the server's admin account, so andvari doesn't keep it on this phone. Sign in with the new master password in the andvari desktop app or in andvari-cli, then make a new recovery kit there.",
        AskOperatorResult.INVALID_EMAIL to "That doesn't look like an email address.",
        MoveResult.MOVED_NOT_VERIFIED to "andvari followed the move, but can't confirm the server at the new address is genuine, so it isn't sending it anything.",
        KitConfirmResult.MISMATCH to "Those groups don't match. Check them against the copy you saved, then try again.",
        KitConfirmResult.REPLACED to "A newer recovery kit was made on another of your devices, so the one shown here doesn't work. Make a new one here, and throw away any copy of the old one.",
        KitConfirmResult.WRONG_PASSWORD to "That master password isn't right, so no kit was made. Try again.",
        LinkCreateResult.NOT_ALLOWED to "This link can't be made here. This server may not let members send invitations, or a vault you chose isn't yours.",
        LinkCreateResult.TOO_MANY_OPEN_LINKS to "You have 20 links open, the most you can have. Cancel one first.",
        LinkCreateResult.TOO_MANY_CONTACTS to "You're connected with 1,000 people, the most an account can have. Remove someone from People first.",
        LinkCreateResult.BAD_LIFETIME to "Choose one of the times offered.",
        ConnectResult.ALREADY_USED to "Someone answered this link before you. Ask the person who sent it for a new one, and compare codes once you're connected.",
        ConnectResult.EXPIRED to "This link has expired. Ask the person who sent it for a new one.",
        ConnectResult.TOO_MANY_CONTACTS to "You're connected with 1,000 people, the most an account can have. Remove someone from People first.",
        VaultActionResult.NOT_OWNER to "Only the vault's owner can do this.",
        VaultActionResult.NOT_ALLOWED to "This vault's rules don't allow that right now.",
        VaultActionResult.READ_ONLY to "This vault is read-only on this device, so nothing can be changed in it. You can still leave it.",
        VaultActionResult.CHANGED_MEANWHILE to "Someone else changed this vault at the same time, so your change wasn't made. Try again.",
        VaultActionResult.OFFER_EXPIRED to "This offer has ended.",
        VaultActionResult.NOT_CONNECTED to "You're not connected with this person on the server. Connect with them first.",
        VaultActionResult.NOT_A_CONTACT_HERE to "You can only add someone you've confirmed on this device. Confirm them in People first.",
        VaultActionResult.LINK_AGAIN to io.silencelen.andvari.core.client.link.ContactWords.PICK_LINK_AGAIN,
        VaultActionResult.NEEDS_NEWER to io.silencelen.andvari.core.client.link.ContactWords.PICK_NEEDS_NEWER,
        VaultActionResult.MEMBER_LIMIT to "They're already in 500 shared vaults, the most anyone can be in.",
        LinkDeviceEnd.EXPIRED to "The link expired. Start again on your other device.",
        LinkDeviceEnd.ALREADY_CLAIMED to "Another device used this link first, so nothing was linked here. Start again on your other device.",
        LinkDeviceEnd.DID_NOT_CHECK_OUT to "Something in the link didn't check out, so nothing was linked and this device signed out. Start again on your other device.",
        LinkDeviceEnd.NO_ANSWER to "The server didn't answer, so nothing was linked. Start a new link on your other device.",
        LinkDeviceEnd.OLD_SEAL to "Nothing was linked: your other device has an older version of andvari. Update andvari there, then start again on your other device.",
        LinkDeviceEnd.NEEDS_NEWER_ANDVARI to "Nothing was linked: your other device has a different version of andvari. Update andvari on both devices, then link again.",
        VaultLogState.NOT_CHECKED_YET to "andvari is still checking this shared vault, so it isn't open here yet.",
        VaultLogState.CONNECT_FIRST to "Someone wants to share a vault with you. Connect with them first.",
        VaultLogState.CONFIRM_FIRST to "Someone wants to share a vault with you. Confirm them on this device first.",
        VaultLogState.LINK_AGAIN to "Someone wants to share a vault with you, but andvari can't confirm their keys any more. Connect again with the person who shared it, then you can accept it.",
        VaultLogState.NEEDS_NEWER to "Someone wants to share a vault with you, but they use something this version of andvari can't check yet, so it can't accept the vault. Update andvari.",
    )
}
