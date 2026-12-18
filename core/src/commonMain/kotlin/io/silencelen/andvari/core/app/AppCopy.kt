package io.silencelen.andvari.core.app

/**
 * The sentences the onboarding and trust design gives word for word (docs/design/2026-11-15-onboarding-trust.md),
 * one key each. IF-3 never carries a display string the server supplied: a state carries a key and the values the
 * sentence names, and each value's type says whose word it is ([InstanceLabel]: the pinned card's; [PersonName]:
 * a contact's own, or only the server's).
 *
 * [english] is the design's sentence, with `{0}`, `{1}`, … where it names something; the entry's comment says what
 * each stands for. The copy is normative (§7.7: "all clients use the same strings, pinned by tests"), so a client
 * that shows its own words for a key is wrong. Where the design gives no sentence there is no key: a state then
 * carries only its typed reason, and the gap is listed in [AppApi].
 *
 * The exception is a **reserved** key ([reserved]): a screen the design gives no wording at all needs names for its
 * parts before it can be built, so those keys exist with an empty [english] until their
 * sentences are final. The key, where it is shown and the values it takes are final; only the sentence is to come. A client
 * shows its own placeholder for a reserved key and nothing a person is meant to rely on.
 */
enum class CopyKey(
    val english: String,
    /**
     * A PLACEHOLDER, not wording: a line the design requires where the design gives no words
     * yet. [english] is a gloss in `⟦…⟧` that says what the line must say, so it is visibly unfinished if a screen shows
     * it. The key, where it is shown and its values are final; the final wording replaces the gloss.
     *
     * A line already worded that must gain a clause not worded yet is awaiting too: [english] is then its
     * words with that clause as a gloss in `⟦…⟧` where it goes, and the whole line is shown as unfinished until the
     * words for it arrive.
     */
    val awaitingOwner: Boolean = false,
) {
    // ---- §2.2, §3.3: addresses and clocks ----

    /** §2.2: an address the origin grammar cannot carry, refused before the Trust Gate opens (R4). */
    ADDRESS_NEEDS_HTTPS_DOMAIN("andvari needs an https address with a domain name for this server."),

    /** §3.3: the server refused an entry dated ahead of its clock (`400 at_ahead`). The device adopts no time the server suggests. */
    CLOCK_AHEAD("Your device's clock is ahead. Set the correct time and try again."),

    // ---- §3: shared vaults ----

    /** §3.4: a vault key that fails the log's commitment is refused; nothing is decrypted or written under it. */
    VAULT_KEY_REFUSED("key doesn't match this vault's history — the server may be misbehaving"),

    /** A shared vault whose grant is in the older seal form: never opened, nothing taken; the owner shares it again. */
    VAULT_OLD_SEAL("andvari can't open this shared vault: it was shared with you by an early test version of andvari, in a form this version no longer reads. The owner still has everything in it. Ask them to share it with you again."),

    /** §3.6: {0} the contact's label, {1} the vault's name (decrypted only after the log and the key checked). */
    INCOMING_VAULT("{0} wants to share “{1}” with you"),
    INCOMING_ACCEPT("Accept"),
    INCOMING_DECLINE("Decline"),

    /**
     * section 3.6: under [INCOMING_VAULT] when this device's record of the sender says the comparison codes were not compared
     * (T12). It names nobody: the label may be the one whoever answered the link chose.
     */
    INCOMING_VAULT_UNCOMPARED("You haven't compared codes with this person. Anyone who saw the link first could be on the other end. Compare codes before you accept."),

    /** §3.6: {0} the sender's name as the server reports it. The vault's name is not shown and nothing is decrypted. */
    INCOMING_CONNECT_FIRST("{0} wants to share a vault with you. Connect with them first."),

    /** §3.6: the copy dialog of a frozen or failed vault. */
    CHECK_WHAT_YOU_COPY("Items in this vault may have been changed by someone the server let in. Check what you copy."),

    /** §3.8: said only once the log verified through the tombstone's head and ends in the owner's signed delete. */
    VAULT_DELETED_FOR_GOOD("deleted for good"),

    /**
     * [SharedVaultRow.deletedNoDayLine]: on a deleted shared vault whose grace end the server did not serve. Names no
     * day: the device's own estimate is shown nowhere, since how long a server keeps a deleted vault is its operator's
     * setting. No values.
     */
    VAULT_DELETED_NO_DAY("Deleted. Its owner can restore it for a while."),

    /** §3.9: the log does not verify. */
    VAULT_HISTORY_FAILED("This shared vault's history doesn't check out — the server may be misbehaving."),

    /** §3.9: a served head below the verified one, or entries this device verified are missing. */
    VAULT_HISTORY_WITHHELD("The server is showing an older version of this vault's history."),

    /** §3.9: an item names history a fetch did not bring; the vault's state does not change (FS-R4). */
    VAULT_HISTORY_HINT("An item mentions history the server hasn't shown"),

    /** §3.9: a member whose key is not a pinned contact's (T-R5). */
    MEMBER_UNVERIFIED("unverified member (as the server names them)"),

    /** §3.9: the mark on the member list while an item's hint is unresolved (FC-10). */
    MEMBERS_MAY_BE_INCOMPLETE("may be incomplete"),

    /**
     * The owner text beside a vault another person owns ([VaultChoiceOwner]) when that owner, as the vault's verified
     * log names them, is not a current contact for that key on this device. Fixed words, never a name; the apps draw
     * it inside the same frame as an owner's label.
     */
    VAULT_OWNER_NOT_A_CONTACT("someone you're not connected with"),

    /**
     * The owner text beside the person's own vaults ([VaultChoiceOwner]): the personal vault, and a shared vault this
     * account owns by the verified log. Drawn alone, never inside the frame an owner's label takes.
     */
    VAULT_OWNER_YOURS("Yours"),

    /** §3.11: a deletion met an unverified head dated more than a day ahead; nothing was signed (FS-R7). */
    DELETION_FAR_FUTURE("One of your shared vaults reports a time far in the future. Try again later."),

    /** §3.11: {0} the member's name (their label where pinned, else as the server names them). */
    MEMBER_DELETED_BY_OPERATOR("{0}'s account was deleted by the server's operator."),
    REMOVE_FROM_THE_LIST("Remove from the list"),

    /** §3.13: the remove dialog, which says what removal does not do (T-R6). */
    REMOVE_MEMBER_WARNING(
        "Removing someone stops the server from giving them this vault. It doesn't change the vault's key: if they kept a copy and the server helps them, they could still read and change what's in it. To be sure, move everything to a new vault.",
    ),
    MOVE_EVERYTHING("Move everything to a new vault"),
    REMOVE_FROM_THIS_DEVICE("Remove from this device"),

    // ---- §4.4, §12.3: the instance card and the Trust Gate ----

    /** §12.3: the gate's title on first use. */
    GATE_TITLE_CONNECT("Connect to this server?"),

    /** §12.3: the gate's title when a server is already set. */
    GATE_TITLE_SWITCH("Switch to a different server?"),

    /** §12.3: the gate's title in the device-link wording. */
    GATE_TITLE_DEVICE_LINK("Is this your server?"),

    /** §12.3 "the existing baseline sentence" (design 2026-07-15 §4.3), kept word for word. */
    GATE_BASELINE("This server will store your encrypted vault and see your account activity (email, sign-ins, item counts). Only continue if you trust it."),

    /** §4.4: {0} what the server calls itself. Nobody vouches for it, which is the point of the sentence. */
    GATE_CALLS_ITSELF("It calls itself “{0}” — nobody you know has vouched for it"),

    /** §12.3: added when the person is about to sign in through a pin that is not a password pin (§4.4). */
    GATE_ENTERING_PASSWORD("You're about to enter your master password for this server."),

    /** §12.3, device-link wording: {0} the origin, {1} what the server calls itself. */
    GATE_DEVICE_LINK_BODY("{0} — it calls itself “{1}”. This device hasn't used it before. Your other device shows the address it links to: continue only if it is exactly the same."),
    GATE_ITS_THE_SAME("It's the same"),
    CANCEL("Cancel"),

    /** §12.3, `kind` change: {0} the name, {1} the origin, {2} "public" or "private". */
    GATE_KIND_CHANGE("{0} ({1}) now says it is a {2} server. This changes who can be offered operator recovery. Continue only if you expected this."),

    /** §4.4: the gate a kit falls back to when its `card0Hash` no longer matches (N2). */
    GATE_KIT_IDENTITY_CHANGED("This server's identity changed since your kit was made. Continue only if you know why"),

    /** The Trust Gate's title for a kit typed by hand. */
    GATE_TITLE_KIT_TYPED("Is this the server on your kit?"),

    /** The body for a kit typed by hand: {0} the address the person typed, {1} what the server calls itself. The buttons are [GATE_ITS_THE_SAME] and [CANCEL]. */
    GATE_KIT_TYPED_BODY("{0} calls itself “{1}”. This device hasn't used it before. Your recovery kit shows your server's address: continue only if it is exactly the same."),

    /** §4.4: every screen that asks for an existing account's master password. {0} the email, {1} the name, {2} the origin. */
    MASTER_PASSWORD_FOR("Master password for {0} on {1} ({2})"),

    /** §4.4: the chain no longer contains the pinned card. The app stops using the instance. */
    CARD_FORK("This server's identity changed in a way andvari can't verify. Don't continue. If you trust the operator, ask them what happened."),
    FORGET_THIS_SERVER("Forget this server"),

    /** §4.4: the chain ends below the pinned card. Nothing stops. */
    CARD_WITHHELD("This server is showing an older version of its identity card"),
    CARD_NOT_SERVED("andvari can't confirm this server is genuine right now, so it isn't sending it anything. Your copy on this device still opens: you can read it and back it up, and changes you make here wait on this device until andvari can confirm the server. andvari will try again by itself. If you won't use this server again, Forget this server is in Settings, under Server: it tells you first about changes that haven't synced."),

    /** [CARD_NOT_SERVED] while signed out (the screen of a changed server at the app's entry), where no copy is open. */
    CARD_NOT_SERVED_ENTRY("This server isn't showing any identity card, so andvari sends it nothing that signs you in: only its card is read. You can't go on with this server until its card checks out."),

    /** §4.4: {0} the name, {1} the old origin, {2} the new origin. */
    CARD_MOVED("{0} ({1}) moved to {2}, signed by its operator"),

    /** §4.4: a store build never follows a move of the baked public instance (T-R7). */
    CARD_MOVED_UPDATE("This server says it moved. Update andvari."),

    /** §4.4: a store build never follows a `kind` change of the baked public instance (T2-Rec). */
    CARD_CHANGED_UPDATE("This server says it changed. Update andvari."),

    /** §4.5: the mark on a name nobody but the server vouches for (a typed-address pin). */
    AS_THE_SERVER_NAMES_ITSELF("(as the server names itself)"),

    // ---- §4.5, §7.7: recovery ----

    /** §4.5, a device without its own mirror of the recovery record: {0} the name, {1} the origin. */
    KEEP_OPERATOR_QUESTION("Your account lets the operator of {0} ({1}) restore it. Keep that?"),
    KEEP_OPERATOR_NOT_NOW("Not now"),
    KEEP_OPERATOR_KEEP("Keep operator recovery"),
    KEEP_OPERATOR_TURN_OFF("Turn it off"),

    /** §4.5, an unsigned change of the recovery key: {0} the name, {1} the origin (T2-R-f). */
    RECOVERY_KEY_CHANGED_TITLE("The recovery key for {0} ({1}) changed without the old key's signature."),
    RECOVERY_KEY_CHANGED_BODY("This can happen when the operator moves the server to a new form of its recovery key, or has lost the old key. It can also mean someone has taken over this server's identity. Keep operator recovery only if the operator has told you why it changed."),
    RECOVERY_KEY_CHANGED_TURN_OFF("Turn off operator recovery"),
    RECOVERY_KEY_CHANGED_KEEP("Keep it with the new key"),
    RECOVERY_KEY_CHANGED_LATER("Later"),

    /**
     * [AccountPrompt.KeepOperatorRecovery.stoppedLine] and [AccountPrompt.RecoveryKeyChanged.stoppedLine]: under either
     * question on a copy stopped at a jump of the server's change counter, whose answer would go to that server.
     */
    RECOVERY_ANSWER_AFTER_SIGN_IN("You can answer this after you sign out and sign in again."),

    /** §7.7: the recovery choice. */
    RECOVERY_QUESTION("How should this account be recovered if you forget your master password?"),
    RECOVERY_ONLY_ME("Only me"),
    RECOVERY_ONLY_ME_DETAIL("You'll save a recovery kit now. If you lose both your master password and your recovery kit, nobody can get your vault back, not even the people who run this server."),

    /** Who can recover, while no record this build can read proves it ([WhoCanRecover.NOT_CONFIRMED]): every app. */
    RECOVERY_NOT_CONFIRMED("andvari can't confirm this yet: the server may still hold a recovery copy of your account, which would let whoever runs it help you get back in."),

    /** [RECOVERY_NOT_CONFIRMED] with the choice that settles it after it, as one line: Android and desktop. */
    RECOVERY_NOT_CONFIRMED_CHOOSE_ONLY_ME("andvari can't confirm this yet: the server may still hold a recovery copy of your account, which would let whoever runs it help you get back in. To make sure no copy is kept, choose Only me."),

    /** §7.7, public wording: {0} the instance name. */
    RECOVERY_OPERATOR("Me, or the operator of {0}"),
    RECOVERY_OPERATOR_DETAIL("The operator keeps a key that can restore your account if you ask."),

    /** §7.7, public wording, shown before anything changes: {0} the instance name, {1} the origin. */
    RECOVERY_WARNING_TITLE("Let the operator of {0} ({1}) restore your account?"),

    /** {0} the instance name. */
    RECOVERY_WARNING_WHAT("With operator recovery on, the people who run {0} hold a key that can restore your account. Restoring it means they can open your vault, every password, note and card in it, and act as you, including in vaults others share with you. They will only use it if you ask, but you are trusting them not to misuse it and to keep that key safe."),
    RECOVERY_WARNING_WHO_CAN_ASK("Anyone who gets into your email can ask them to reset your account. A request waits 7 days, and your signed-in devices can cancel it."),
    RECOVERY_WARNING_KIT("You will still get your own recovery kit, and you can turn this off later in Settings."),
    RECOVERY_WARNING_UNDERSTAND("I understand that the operator could open my vault and act as me."),
    RECOVERY_TURN_ON("Turn on operator recovery"),
    RECOVERY_KEEP_PRIVATE("Keep it private"),

    /** §7.7: turning operator recovery off later. */
    RECOVERY_TURN_OFF_NOTE("This deletes the operator's recovery copy from the server. It cannot undo a copy the operator may already have made."),

    /** §7.7, private (family) wording: {0} the instance name. */
    FAMILY_RECOVERY_OPERATOR("Me, or the person who runs {0}"),
    FAMILY_RECOVERY_OPERATOR_DETAIL("They can restore your account if you forget your master password."),

    /** {0} the instance name, {1} the origin. */
    FAMILY_RECOVERY_WARNING_TITLE("Let the person who runs {0} ({1}) restore your account?"),
    FAMILY_RECOVERY_WARNING("With this on, they keep a key that can restore your account. Restoring it means they could open your vault, every password, note and card in it, and act as you. Anyone who gets into your email can ask them to reset your account; a request waits 7 days, and your signed-in devices can cancel it. Choose this only if you trust the person who runs this server with your passwords. You will still get your own recovery kit."),
    FAMILY_RECOVERY_UNDERSTAND("I understand that the person who runs this server could open my vault and act as me."),

    /** §7.7, variant R: sign-up on a public instance shows no choice, only this. */
    RECOVERY_KIT_ONLY("You'll save a recovery kit now. If you lose both your master password and your recovery kit, nobody can get your vault back."),

    // ---- §6: links, contacts and codes ----

    /** §6.7: {0} the creator's name. */
    CONNECT_QUESTION("Connect with {0} (as they call themselves)?"),
    CONNECT("Connect"),

    /** §6.7 step 8: {0} the vault's name, {1} the contact's label. */
    SHARE_ONCE_COMPARED("Share {0} with {1} once you've compared codes"),

    /** §6.7 step 8: the warning a share with an uncompared contact is released behind (T-B2). */
    UNCOMPARED_WARNING("You haven't compared codes with this person. Anyone who saw the link first could be on the other end."),

    /** §6.7: {0} the instance name, {1} the creator's name. */
    JOIN_TO_CONNECT("Create an account on {0} to connect with {1}"),

    /** §6.7 dead end: {0} the invite's instance, {1} its origin, {2} the instance this app is signed in to. */
    OTHER_INSTANCE("This invite is for {0} ({1}). You're signed in to {2}. Connecting means using an account on that other server."),

    /** {0} the invite's instance. */
    OTHER_INSTANCE_SWITCH("Switch to {0}"),

    /**
     * The words for [InviteResult.NOT_USABLE_SIGNED_IN] on a register
     * link: {0} the server's name, {1} its address (the pinned card's, of the instance this app is signed in to).
     */
    ALREADY_SIGNED_IN_THERE("This link creates a new account on {0} ({1}). You're already signed in there. andvari didn't use the link, so it still works for whoever it was meant for. To connect with the person who sent it, ask them to choose Connect with someone and send you that link."),

    /** The same for an enrol link: [ALREADY_SIGNED_IN_THERE] without its last sentence (a host-minted link has no person to connect with). */
    ALREADY_SIGNED_IN_THERE_ENROL("This link creates a new account on {0} ({1}). You're already signed in there. andvari didn't use the link, so it still works for whoever it was meant for."),

    /** §6.7 dead end: {0} the creator's name, {1} the instance name. */
    NOT_TAKING_ACCOUNTS("{0} invited you to connect on {1}, but that server isn't taking new accounts right now."),

    /** {0} the creator's name. */
    NOT_TAKING_INVITATION_ONLY("It is invitation-only: ask {0} for an invitation link."),
    NOT_TAKING_CLOSED("It is closed."),
    NOT_TAKING_FULL("It is full."),

    /** §6.7: offered on a private instance where members may create register links. */
    SEND_INVITATION_INSTEAD("Send an invitation instead"),

    /** §6.8 step 6: {0} the contact's label. Only a matched code replaces the pin. */
    CONTACT_KEY_CHANGED("{0}'s key is different from the one you connected with. That shouldn't happen: someone may be posing as them. Compare codes with them in person or on a call before you accept the new key."),

    /** §6.9: {0} the device the contact was made on, as the person named that device; {1} the contact's label. */
    PERSON_FROM_OTHER_DEVICE("New person from your {0}: {1} — Use on this device?"),

    /**
     * §6.9, when the device that made the contact is not one this app can name (it is gone from the account's
     * devices, or the list could not be read): {0} the contact's label. The design's sentence with "another of your
     * devices" in the device's place.
     */
    PERSON_FROM_ANOTHER_DEVICE("New person from another of your devices: {0} — Use on this device?"),

    /** §6.9: a contact that is not current on this device. */
    CONFIRM_ON_THIS_DEVICE("confirm on this device"),
    COMPARE_CODES("Compare codes"),

    /** §6.11: a failed comparison changes nothing. */
    CODES_DO_NOT_MATCH("The codes don't match. Don't share anything with this person until you've talked."),

    // ---- §7: sign-up ----

    /** §7.2: the mail outbox is stalled (`503 mail_unavailable`), for every address alike (R8). */
    MAIL_UNAVAILABLE("We can't send email right now. Try again in a while."),

    /** §11.4: under every "we sent a code" answer, which is the same whether or not the address has an account. */
    EMAIL_CHECK_SPAM("If no email arrives in a few minutes, check spam or try again."),

    /** §7.4: every over-quota refusal, per mutation or per request. */
    OWNER_OUT_OF_SPACE("This vault's owner is out of space on this server."),

    /** §7.6. */
    AGE_13_OR_OLDER("I am 13 or older"),

    // ---- §8: devices ----

    /** §8.1, beside the QR on the existing device: {0} the name, {1} the origin. */
    DEVICE_LINK_SHOW("On the new device, open andvari → Sign in → Link from your other device and scan this. It links to {0} ({1})."),

    /** §8.2 step 0: a device link that arrived anywhere but "Link from your other device". Nothing starts. */
    DEVICE_LINK_GOES_ELSEWHERE("To add this device to your account, open Sign in → Link from your other device and scan the code there."),

    /** §8.2 step 5, on the existing device: {0} the new device's name, {1} its platform. */
    DEVICE_LINK_ADD("Add {0} ({1})? Type the six digits shown on the new device"),

    /** §8.2 step 8: the bundle disagreed with the pin made before the claim. The device signed out. */
    DEVICE_LINK_WRONG_SERVER("This isn't the server your other device uses. Nothing was linked."),
    DEVICE_LINK_CANCELLED("Linking was canceled"),

    /** §8.5: the one-tap list on a device that signed in with only the password. */
    PEOPLE_TITLE("People you've connected with"),
    PEOPLE_BODY("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. Untick anyone you don't recognize."),

    /** §8.5: the same, for an account whose recovery record says operator. */
    PEOPLE_BODY_OPERATOR("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. Because you chose admin recovery, the server's admin could have added someone. Untick anyone you don't recognize."),
    PEOPLE_USE("Use these on this device"),
    PEOPLE_LATER("Later"),

    // ---- §9: the operator ----

    /** §9.3 step 1. */
    LOST_PASSWORD_AND_KIT("I lost my master password and my recovery kit"),
    ASK_THE_OPERATOR("Ask the operator for help"),
    ASK_OPERATOR_WHO_CAN("Anyone who gets into your email can ask too. The operator waits 7 days and checks with you, and your other devices can cancel."),

    /** §9.3 step 1, beside the request code. */
    REQUEST_CODE_READ_OUT("Read this to the operator when they contact you."),

    /**
     * §9.3 step 4: shown with the delivered account's ID before any new password can be set. The design quotes it
     * without a closing full stop.
     */
    RECOVERY_CHECK_ACCOUNT_ID("Check this against the account ID in an earlier andvari email to you. If it is different, stop"),

    /** §9.3 step 2, on every signed-in device of the account. */
    RECOVERY_REQUEST_ALERT("Someone asked the operator to reset your account. If this wasn't you, cancel it."),

    /**
     * [AccountPrompt.RecoveryRequest.stoppedLine], under the alert's line on a copy stopped at a jump of the server's
     * counter: the Cancel is the one ask such a copy still sends. Approved wording.
     */
    RECOVERY_REQUEST_CANCEL_OVER_STOP("You can still cancel it here, although andvari stopped using this server on this device."),

    /** §9.5: a setup link opened on a phone, which then does nothing else. */
    SETUP_LINK_NEEDS_COMPUTER("This link sets up a server's operator account. Open it in the andvari desktop app, or with andvari-cli operator enrol."),

    /** §6.7 Resume. */
    FINISH_SERVER_SETUP("Finish setting up this server"),

    // ---- §10: the recovery kit ----

    KIT_TITLE("andvari recovery kit"),
    KIT_KEEP_PRIVATE("Keep this private. Anyone with this kit and your email address can reset your master password and open your vault."),

    /** {0} the account ID: the identity fingerprint's short form, 32 hex. */
    KIT_ACCOUNT_ID("Your account ID: {0}"),
    KIT_HOW_TO_RECOVER("To recover: open andvari → Sign in → Forgot your master password? → Scan your recovery kit"),

    /** {0}, {1}, {2}: the three group numbers, 1 to 11. */
    KIT_TYPE_GROUPS("Type groups {0}, {1} and {2}"),

    /** §10, §12.1: a kit scanned or pasted on "Scan an invite". No directions, on purpose (FC-9). */
    KIT_NOT_AN_INVITE("This is a recovery kit, not an invite."),

    /** §10: before anything is sent. {0} the email from the kit, {1} the name, {2} the origin. */
    KIT_RECOVER("Recover {0} on {1} ({2})"),

    // ---- §12.1: the first screen ----

    FIRST_SCAN_INVITE("Scan an invite"),
    FIRST_PASTE_LINK("Paste a link"),

    /** The first button on desktop. */
    FIRST_PASTE_INVITE_LINK("Paste an invite link"),
    FIRST_CREATE_ACCOUNT("Create an account on andvari"),
    FIRST_CREATE_ACCOUNT_LINE("Free · best effort · offered in the US · 13+"),

    /** The second button's label when `signup.full` is set; the button is then disabled. */
    FIRST_SIGNUP_FULL("Sign-up is full right now"),
    FIRST_OWN_SERVER("Use your own server"),
    FIRST_SIGN_IN("Already have an account? Sign in"),
    SIGN_IN_LINK_DEVICE("Link from your other device"),
    SIGN_IN_PASSWORD("Email and master password"),

    /** [EntryScreen.SignInServer]'s title: the step asks only which server the account is on. [SIGN_IN_PASSWORD] stays the press to it and the next step's title. */
    SIGN_IN_SERVER_TITLE("Which server is your account on?"),

    SIGN_IN_FORGOT("Forgot your master password?"),
    SIGN_IN_SCAN_KIT("Scan your recovery kit"),

    // ---- screens the design gives no wording: approved words ----

    /** [EntryScreen.Server], the first button: create an account on the server on show. Its name is left out on purpose: the heading carries it. */
    SERVER_CREATE_ACCOUNT("Create an account here"),

    /** [EntryScreen.Server], the second button: sign in on the server on show. */
    SERVER_SIGN_IN("Sign in"),

    /** [EntryScreen.Server], where the first button would be, when the server takes accounts by invitation link only. */
    SERVER_INVITATION_ONLY("This server is invitation-only. To create an account, ask someone who uses it for an invitation link."),

    /** [EntryScreen.Server], where the first button would be, when the server is closed or full; [NOT_TAKING_CLOSED] or [NOT_TAKING_FULL] follows. */
    SERVER_NOT_TAKING_ACCOUNTS("This server isn't taking new accounts right now."),

    /** [EntryScreen.LinkRequired]: the title. */
    LINK_REQUIRED_TITLE("This device needs to be linked"),

    /** [EntryScreen.LinkRequired]: {0} the account's address, {1} the instance's name, {2} its origin. It says the password was right. */
    LINK_REQUIRED_BODY(
        "{0} on {1} ({2}) has “New devices must be linked” turned on, and this device is new to it. Your master password was right. " +
            "Link this device from one you already use. If you have none, recover the account with your recovery kit, which sets a new master " +
            "password and turns this setting off.",
    ),

    /** Under [OWNER_OUT_OF_SPACE] when the refused account owns the vault ([SharedVaultRow.outOfSpaceLine]). */
    OWNER_OUT_OF_SPACE_YOURS("This wasn't saved. You own this vault: to make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space."),

    /** Under [OWNER_OUT_OF_SPACE] when someone else owns the vault ([SharedVaultRow.outOfSpaceLine]). */
    OWNER_OUT_OF_SPACE_THEIRS("This wasn't saved. Ask the vault's owner to free up space."),

    // ---- Lines whose words must stay true in every state they show in (each comment says what the line must say) ----

    /**
     * [DevicesScreen.revokeLine], always on the Devices screen (§4.4): revoking a lost device stops it syncing and does
     * not wipe it; its copy stays encrypted under the master password.
     */
    DEVICES_REVOKE_DOES_NOT_WIPE("Signing out a device stops it syncing, but doesn't wipe it. Next time it's online, it needs your master password to open what's on it. Changes it hasn't sent stay there and go out only if it signs in again. A device that doesn't keep a copy between uses can lose them."),

    /**
     * [EntryScreen.SignUpCode.codeLine], above the code field on phone and desktop. {0} the address as typed. It must
     * stay true for an address that already has an account, which gets no code (so not "We sent a code to {0}").
     */
    SIGN_UP_CODE_LINE("If {0} can be used for a new account, a 6-digit code is on its way there. If you already have an account with it, you'll get an email that says so instead, at most one a day."),

    /** [EntryScreen.KitRecover.setsPasswordLine] (§10): this sets a new master password for that existing account. The email from the kit is passed as {0} and not shown: the
     * title right above names it. */
    KIT_RECOVER_SETS_PASSWORD("This sets a new master password for that account, signs it out on its other devices and turns off two-step sign-in. You'll save a new recovery kit afterwards."),

    /**
     * The iPhone's AutoFill part, for a login it was asked to save and did not keep because no account key is published
     * here ([SaveNotQueued.NO_PUBLISHED_KEY]). It must stay true for each cause: nobody signed in, andvari not unlocked
     * on this phone since sign-in, or the server's rule keeps no copy on devices.
     */
    SAVE_NOT_KEPT_NO_ACCOUNT("This login wasn't saved. Open andvari, sign in or unlock if it asks, and add the login there."),

    /**
     * The iPhone's AutoFill part, for a login it was asked to save and did not keep because the save queue does not take
     * it ([SaveNotQueued.NOT_TAKEN]): no password, a blank site, a field or the site too long, or the sealed login over
     * the size bound.
     */
    SAVE_NOT_KEPT_NOT_TAKEN("This login wasn't saved: it's missing a password or a site, or it's too long. You can try adding it in andvari."),

    /**
     * The iPhone's AutoFill part, for a login it was asked to save and did not keep because the account already has as
     * many saves waiting as the queue holds ([SaveNotQueued.QUEUE_FULL]).
     */
    SAVE_NOT_KEPT_QUEUE_FULL("This login wasn't saved: too many logins from autofill are already waiting. Open andvari, check the waiting logins, and add this one there."),

    /**
     * The iPhone's AutoFill part, for a login it was asked to save and did not keep because sealing or writing it failed
     * on this phone ([SaveNotQueued.FAULT]); also where the AutoFill part could not start at all.
     */
    SAVE_NOT_KEPT_FAULT("This login wasn't saved, because something went wrong on this phone. Open andvari and add it there."),

    /**
     * The iPhone's AutoFill part, for a password an app offered for saving that names no website, only its App ID
     * ([SaveNotQueued.APP_ID_NOT_A_SITE]): refused, and nothing was written.
     */
    SAVE_NOT_KEPT_APP_ID("andvari didn't save this password: this app didn't say which website it's for. To keep it, add it in the andvari app."),

    /**
     * The iPhone's AutoFill part: the title of the confirm before it fills a login that is not for the website asking, or
     * any login when the request names no website ([FillPickAsk]). One title for every line below.
     */
    FILL_OTHER_SITE_TITLE("Fill this login?"),

    /** The confirm's line for a login of another website: {0} the website asking, {1} the login's website. */
    FILL_OTHER_SITE_LINE("This login is saved for {1}, not for {0}. Fill it only if you know {0} belongs to {1}."),

    /** The confirm's line when the request names no website (only an App ID, or none): {0} the login's website. */
    FILL_OTHER_SITE_LINE_NO_SITE("This login is saved for {0}, but andvari can't tell which website is asking. Fill it only if you're signing in to {0}."),

    /** The confirm's line for a login saved for no website (an Android app's address only, or none): {0} the website asking. */
    FILL_OTHER_SITE_LINE_NO_LOGIN_SITE("This login isn't saved for a website, so andvari can't check it against {0}. Fill it only if you use this login on {0}."),

    /** The confirm's line for a login saved for no website, when the request names no website either. */
    FILL_OTHER_SITE_LINE_NEITHER_SITE("andvari can't tell which website is asking, and this login isn't saved for a website. Fill it only if you're sure it belongs here."),

    /**
     * The confirm's line for a plain-http page and a login saved for the secure version of its site: {0} the page with
     * its http:// scheme, {1} the host of the login's address that would be for the page if the page were secure.
     */
    FILL_OTHER_SITE_LINE_NOT_SECURE("This login is for the secure version of {1}, and this page isn't secure ({0}), so others could see what you fill in. Fill it only if you trust this connection."),

    /** The confirm's press that fills: the only press that releases the login. */
    FILL_OTHER_SITE_FILL("Fill anyway"),

    /** The confirm's press that fills nothing. */
    FILL_OTHER_SITE_CANCEL("Cancel"),

    /**
     * The iPhone's AutoFill part, the Face ID reason shown before it makes a passkey for a site: {0} is the site id, cut
     * to one short line as a prompt cuts a name ([io.silencelen.andvari.core.ios.IosHostChoices.makePasskeyReason]).
     */
    PASSKEY_MAKE_UNLOCK("Unlock andvari to create a passkey for “{0}”"),

    /**
     * The iPhone's AutoFill part, for a site that asked for a new passkey while the open copy already holds one the site
     * named as its own ([PasskeyMade.Excluded]): nothing was made.
     */
    PASSKEY_NOT_MADE_EXCLUDED("andvari already has a passkey for your account on this site, so no new one was created."),

    /**
     * The iPhone's AutoFill part, for a site that asked for a new passkey of no kind this client makes
     * ([PasskeyMade.NotSupported]): nothing was made.
     */
    PASSKEY_NOT_MADE_NOT_SUPPORTED("andvari can't create the kind of passkey this site asks for, so none was created."),

    /**
     * The iPhone's AutoFill part, for a new passkey that could not be kept for the app ([PasskeyMade.NotKept]), whatever
     * the reason: the site was given nothing.
     */
    PASSKEY_NOT_MADE_NOT_KEPT("No passkey was created, and the site wasn't given one: andvari can't keep a new passkey on this phone right now. Open andvari, sign in or unlock if it asks, then try again."),

    /**
     * [RecoveryScreen.kitVoidsOldLine], beside "Make a new recovery kit" in Settings, before the person starts:
     * the kit they hold stops working the moment the new one is made, and until the new one is
     * confirmed every unlock asks for a kit again.
     */
    PEOPLE_BODY_OPERATOR_UNKNOWN("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. If you chose admin recovery, the server's admin could have added someone. Untick anyone you don't recognize."),
    KIT_NEW_VOIDS_OLD("Your current kit stops working as soon as the new one is made. If andvari locks before you've saved and checked it, unlocking within 24 hours brings you back to it."),

    /**
     * [LiveUpdates.line]: one quiet line on the open vault while live updates cannot connect. It
     * must not alarm or ask for anything: the vault is fine and syncs when opened or brought to the front.
     */
    /**
     * [AccountDeletedNotice.line]: the first screen, once, after this device deleted the
     * account. {0} the account's address, {1} the server's name, {2} its address.
     */
    ACCOUNT_DELETED_DONE("{0} on {1} ({2}) was deleted. Everything only that account held is gone from the server, and nothing of it is left on this device."),

    /**
     * [AccountDeletedNotice.line] since a confirmed deletion leaves this device as new for that server:
     * the server is forgotten with the account, its pin and address included. {0} the account's address,
     * {1} the server's name, {2} its address, all as this device knew them before the deletion.
     */
    ACCOUNT_DELETED_SERVER_FORGOTTEN("{0} on {1} ({2}) was deleted. Everything only that account held is gone from the server, and nothing of it is left on this device. This device has also forgotten {1}: to use it again, connect to it by its address, as on a new device."),

    /** [ForgetUnknownDeletion.unsentLine]: {0} the number of changes made here and not sent that go (more than one). */
    DELETION_UNKNOWN_FORGET_UNSENT("{0} changes on this device haven't synced yet. If you continue, they're lost."),

    /** [ForgetUnknownDeletion.unsentLine] for exactly one change not sent. */
    DELETION_UNKNOWN_FORGET_ONE_UNSENT("1 change on this device hasn't synced yet. If you continue, it's lost."),

    /** [ForgetUnknownDeletion.unsentLine] where every change made here was sent. */
    DELETION_UNKNOWN_FORGET_ALL_SENT("Every change on this device has synced."),

    /**
     * [ForgetServerCheck.countLine] where this device cannot count the changes made here that never reached the server,
     * save where the lock of the account's own stopped copy is the only thing that hides it ([RESTORED_UNSENT_UNKNOWN]
     * then): another copy is held there (another account's, or a second one of the same account's: a copy at rest beside a
     * vault held in memory, or one kept from a former address of the server), a part of what this device keeps cannot be
     * read now, or, with no copy there stopped, the vault is locked. Forgetting the server deletes any there are with the
     * copies. This line offers no backup file.
     */
    FORGET_SERVER_UNSENT_UNKNOWN("andvari can't tell whether changes on this device haven't synced yet. If you continue, any that haven't are lost when you forget this server."),

    /** [ForgetUnknownDeletion.unsentLine] where this device cannot count them (its copy is not open). */
    DELETION_UNKNOWN_FORGET_UNSENT_CANNOT_TELL("andvari can't tell whether changes on this device have synced. If you continue, any that haven't are lost."),

    /**
     * [AccountDeletedNotice.line] where this device still keeps something of another account at that server (its copy, a
     * record of its identity key, a device's row or an address's record, a record kept under its id there; no copy is
     * claimed): {0} the address, {1} the server's name, {2} its address.
     */
    ACCOUNT_DELETED_SERVER_KEPT("{0} on {1} ({2}) was deleted. Everything only that account held is gone from the server, and nothing of it is left on this device. This device still knows {1}, because it still keeps something of another account there."),

    /**
     * [LockedScreen.endLine] and [EntryScreen.FirstRun.sessionNotConfirmed]: the session ended on this device because it
     * could not be confirmed with its server in time; never "signed out by its server".
     */
    SESSION_NOT_CONFIRMED("andvari couldn't confirm with your server in time that you're signed in. It didn't try again, so none of your other devices were signed out. Sign in again."),

    /**
     * [AppSnapshot.keptSignedOutSignOutFirstLine], [LockedScreen.endLineBesideSignOut] and
     * [EntryScreen.FirstRun.sessionNotConfirmedBesideSignOut]: the end of a session this device could not confirm, said
     * wherever a way out that signs that kept account out stands beside it. Must not tell them to sign in again. No values.
     */
    SESSION_NOT_CONFIRMED_SIGN_OUT_FIRST("andvari couldn't confirm this device's session with your server in time. It didn't try again, so none of your other sessions was ended."),

    /**
     * [AccountSnapshot.endLine]: the copy is open read-only after the session ended on this device because it could not be
     * confirmed with its server in time; never "signed out by its server".
     */
    SESSION_NOT_CONFIRMED_COPY_OPEN("andvari didn't hear back from your server in time to confirm you're signed in. Sign in again. This is the copy kept on this device, read-only."),

    /** [LinkPasswordResult.PROOF_REFUSED]: the link's password screen stays on show with this line. */
    LINK_PROOF_REFUSED_TYPE_CURRENT("The server didn't take this master password, although it opens this device's copy: the password may have been changed on another device since this device last opened the account. The link is still open, so enter the account's current master password, and if it hasn't been changed, tell the server's admin."),

    /**
     * [ForgetUnknownDeletion.offerLine]: where a deletion's outcome is not known, the offer to forget the account on this
     * device (on the deletion screen, the lock screen and the first screen's notice).
     */
    DELETION_UNKNOWN_FORGET_OFFER("Forget this account on this device"),

    /**
     * [ForgetUnknownDeletion.confirmLine]: the confirmation before that forgetting. {0} the account's address, {1} the
     * server's name, {2} its address.
     */
    DELETION_UNKNOWN_FORGET_CONFIRM("Forget {0} on {1} ({2}) on this device? This device's copy of the account is deleted, and changes on this device that haven't synced yet are lost. This device still knows {1}. If the account wasn't deleted, it is still on the server, and you can sign in to it again. andvari asks the server to sign this device out there."),

    /**
     * [DeletionOutcomeUnknownNotice.line]: the first screen, after a deletion sent from here got
     * no answer and the server then signed this device out. {0} the account's address, {1} the server's name, {2} its address.
     */
    ACCOUNT_DELETION_UNKNOWN("andvari can't tell yet whether {0} on {1} ({2}) was deleted. Sign in again to find out: if it opens, the account is still there."),

    /**
     * [HeldOperatorAccount.line]: the first screen of a phone whose account a
     * handover made its server's operator. {0} the account's address, {1} the server's name, {2} its address.
     */
    OPERATOR_HELD_ON_PHONE("{0} is now the admin account of {1} ({2}), and the admin account can't be used on a phone. This phone stopped using it and sends nothing with it. Its copy stays here, locked, until you remove it. Use the account in the andvari desktop app."),

    /**
     * [HeldOperatorAccount.removeLine] when the device counted what it had not sent: the confirmation before
     * [EntryApi.removeHeldOperatorAccount]. {0} the account's address, {1} the number of changes not sent.
     */
    OPERATOR_HELD_REMOVE_LOSES("This deletes this phone's copy of {0}. {1} changes on this phone haven't synced yet. If you continue, they're lost. The account itself and everything already on the server stay."),

    /** [HeldOperatorAccount.removeLine] when the device could not count what it had not sent. {0} the account's address. */
    OPERATOR_HELD_REMOVE_UNKNOWN("This deletes this phone's copy of {0}. This phone can't tell whether changes on it haven't synced yet. If you continue, any that haven't are lost. The account itself and everything already on the server stay."),

    /**
     * [HeldOperatorAccount.line] on a phone that keeps no copy ([HeldOperatorAccount.keptNoCopy]: the server's rules allow
     * none on devices) and counted no change it had not sent. {0} the account's address,
     * {1} the server's name, {2} its address.
     */
    OPERATOR_HELD_ON_PHONE_NO_COPY("{0} is now the operator account of {1} ({2}), and the operator account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none. Use the account in the andvari desktop app."),

    /** As [OPERATOR_HELD_ON_PHONE_NO_COPY], where the phone counted more than one change not sent: {3} their number. */
    OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY("{0} is now the operator account of {1} ({2}), and the operator account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none. {3} changes made on this phone that weren't sent yet were lost when it stopped. Use the account in the andvari desktop app."),

    /** As [OPERATOR_HELD_ON_PHONE_NO_COPY], where the phone counted one change not sent. */
    OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_ONE("{0} is now the operator account of {1} ({2}), and the operator account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none. 1 change made on this phone that wasn't sent yet was lost when it stopped. Use the account in the andvari desktop app."),

    /** As [OPERATOR_HELD_ON_PHONE_NO_COPY], where the phone could not count what it had not sent (it stopped while locked). */
    OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN("{0} is now the operator account of {1} ({2}), and the operator account can't be used on a phone. This phone stopped using it and sends nothing with it. This server doesn't allow a copy on devices, so this phone kept none. Anything made on this phone that wasn't sent yet was lost when it stopped, and this phone can't tell whether there was any. Use the account in the andvari desktop app."),

    /** [HeldOperatorAccount.removeLine] on a phone that keeps no copy, whatever it counted. {0} the account's address. */
    OPERATOR_HELD_REMOVE_NO_COPY("This removes {0} from this phone. It kept no copy of it. The account itself and everything already on the server stay."),

    LIVE_UPDATES_NOT_CONNECTED("andvari isn't getting changes as they happen right now. Changes from your other devices show up the next time this vault syncs."),

    // ---- §3.13 "Move everything to a new vault" (the web's walk) ----

    /** [OperatorConsole.serverSentBadRows]: one line above the console's lists. */
    OPERATOR_SERVER_SENT_BAD_ROWS("The server sent rows this computer won't show, because something in them isn't what it should be, so a list may be missing entries or show a name left blank. Nothing was done with them."),

    /** [OperatorResult.CARD_STORED_NOT_SHOWN] and [OperatorConsole.cardStoredNotShown]. */
    OPERATOR_CARD_STORED_NOT_SHOWN("The server says it stored the new identity card but doesn't show it yet, and no other card change can be signed until it does. Look again later."),

    /** [OperatorResult.CARD_REFUSED_HERE]: this computer's own refusal, nothing sent. */
    OPERATOR_CARD_REFUSED_HERE("This computer didn't send that card change: it changes nothing, or a value isn't valid here. The server wasn't asked."),

    /**
     * [SharedVaultRow.unfinishedMove] and [UnfinishedVaultMove.line] while the old vault's deletion is signed and waiting:
     * {0} the old vault's name, {1} the new vault's name (empty when this device does not know it).
     */
    MOVE_DELETE_WAITING("The move out of “{0}” into “{1}” didn't finish. “{0}” can't be changed until it does, and its deletion, which is waiting for the server, can't be taken back. Choose Finish the move to carry on."),

    /**
     * [VaultActionResult.MOVE_DELETE_WAITING]: a change to a vault whose deletion by a move is signed and waiting was
     * refused before anything was signed or sent (a member added, removed or given another role, an ownership offer, a
     * rename, a delete, a share released from a link). No placeholder.
     */
    MOVE_WAITING_REFUSED("This vault's deletion is waiting for the server, so it can't be changed until its move is finished. Finish the move first."),

    /** [RecoveryChangeResult.ESCROW_WRONG_FORM]. No placeholder. */
    ESCROW_WRONG_FORM("This server no longer takes the recovery copy this version of andvari makes, so nothing was stored or changed. Update andvari and try again, and if it happens again, tell the server's admin."),

    /** [SharedVaultRow.readOnlyLine]: {0} the old vault's name, {1} the new vault's name (empty when not known here). */
    MOVE_WAITING_READ_ONLY("“{0}” is read-only on this device while its deletion waits for the server. Finish the move into “{1}” to go on."),

    /**
     * [MoveStoredNotice.line]: the old vault's deletion by a move was stored outside the move. {0} the old vault's name,
     * {1} the new vault's, {2} how many items this device holds that were added after the copies, {3} how many were
     * changed after their copy; each count with its noun ([countedItems]), so a count of one reads in its one-form.
     */
    MOVE_STORED_OUTSIDE("The server deleted “{0}” before its move into “{1}” was finished. This device still has its copy, with changes that aren't in “{1}” yet: {2} added and {3} changed after the copy. Copy them now. Anything another member added that this device never received can't be saved here."),

    /** The same notice when nothing was added or changed after the copies: {0} and {1} as above. */
    MOVE_STORED_OUTSIDE_NOTHING_LATE("The move into “{1}” didn't finish because the server deleted “{0}” first. Everything this device had of “{0}” is already in “{1}”, but anything another member added that this device never received can't be saved here."),

    /** After [SharedVaultsApi.bringLateIntoMove]: {0} how many items were copied, {1} the new vault's name. */
    MOVE_STORED_COPIED("Items copied into “{1}”: {0}."),

    /** The same for a move that stopped before the old vault's deletion was signed: the same placeholders. */
    MOVE_UNFINISHED("The move out of “{0}” into “{1}” didn't finish, and everything is still in “{0}”. Move everything again to carry on."),

    /** [MoveEverythingScreen.startsFresh]: before the person starts. {0} is not filled. */
    MOVE_STARTS_FRESH("The new vault made last time has someone in it who isn't part of this move, so andvari makes a fresh one. The one made last time holds only copies, and is deleted when this move finishes."),

    /** [MoveEverythingScreen.whatMoves], before the person starts. */
    MOVE_ONLY_LIVE_ITEMS("Only the items move. Items in the trash and earlier versions of items stay with the old vault, and go when it is erased for good."),

    /** [ReplacePasswordResult.ANSWER_REPLACED] and [EntryScreen.OperatorHelp.answerReplaced]. */
    ASSIST_ANSWER_REPLACED("The answer on the server isn't the one this device opened. The server's admin needs to upload it again. This request is kept, so you don't need to start again."),

    /** [AssistKeyChange.line]: {0} the date the app formats from [AssistKeyChange.rotatedAtMs]. */
    ASSIST_RECOVERY_KEY_ROTATED("This server's recovery key changed on {0}, and the old key signed the change. Your request goes on, and only an answer signed by the new key is accepted."),

    /** [AssistKeyChange.warningBody], under [RECOVERY_KEY_CHANGED_TITLE]. */
    ASSIST_RECOVERY_KEY_CHANGED_BODY("Your server's recovery key changed in a way andvari can't verify, so andvari has stopped this request and opens nothing the server sends for it. Unless your admin told you why, cancel it."),

    /** [AssistKeyChange.stop]: the warning's default button. */
    ASSIST_KEY_CHANGED_STOP("Stop this request"),

    /** [AssistKeyChange.keepWaiting]: the warning's second button. */
    ASSIST_KEY_CHANGED_KEEP_WAITING("Keep waiting"),

    /** [EntryScreen.OperatorHelp.requestUnknown], [ReplacePasswordResult.REQUEST_UNKNOWN] and [CodeResult.REQUEST_UNKNOWN]. */
    ASSIST_REQUEST_UNKNOWN("The server no longer knows this request. This device keeps it until its time runs out, in case the server finds it again. Wait, or start again with a new request."),

    /** The first button beside [ASSIST_REQUEST_UNKNOWN]: the screen stays. */
    ASSIST_REQUEST_UNKNOWN_WAIT("Wait"),

    /** The second button beside [ASSIST_REQUEST_UNKNOWN]: this request is dropped and a new one can be made. */
    ASSIST_REQUEST_UNKNOWN_START_AGAIN("Start again"),

    /** [LateRecoveryNotice.line] for [LateRecoveryResult.RESET]: {0} the address, {1} the server's name, {2} its address. */
    LATE_RECOVERY_RESET("The master password of {0} on {1} ({2}) was reset. Sign in with the new one to make your new recovery kit."),

    /** [LateRecoveryNotice.line] for [LateRecoveryResult.REFUSED]: the same placeholders. */
    LATE_RECOVERY_REFUSED("The reset of {0} on {1} ({2}) didn't go through. Your master password is unchanged."),

    /** [LateRecoveryNotice.line] for [LateRecoveryResult.UNKNOWN]: the same placeholders. */
    LATE_RECOVERY_UNKNOWN("andvari couldn't tell whether the reset of {0} on {1} ({2}) went through. Try the new master password, then the old one."),

    /** [RecoveryScreen.unreadableLine]: {0} how many requests the server sent that this device cannot show. */
    RECOVERY_REQUESTS_SOME_UNREADABLE("This list may be incomplete: {0} more requests can't be shown here. Tell your admin."),

    /** [AppSnapshot.containedFaultLine]. */
    CONTAINED_FAULT("Something went wrong in the background. andvari stopped it, and nothing was lost. If it keeps happening, restart andvari."),

    /**
     * The `KEYS_NOT_KNOWN_HERE` value of every result of an action that proves the master password: the server refused
     * the proof while this session knows that the account's keys on the server are not the ones this device knows.
     */
    KEYS_NOT_KNOWN_HERE("andvari couldn't confirm your account's security details with this server, so nothing was changed. That isn't a wrong password: ask the server's admin what changed."),

    /** [OperatorConsole.outgoingKeyLine]: {0} the outgoing recovery key's fingerprint, {1} the current one's. */
    OPERATOR_COPY_ON_OUTGOING_KEY("The server says this account's recovery copy was made for the outgoing recovery key {0}, before the key changed to {1}. You need both recovery sheets: the current one signs the answer, and the outgoing one opens the copy."),

    /** [InstanceDetails.pinnedCard0Label]. */
    INSTANCE_CARD0_PINNED("The fingerprint this server was set up with, as this device first saw it. Compare it with the one the server's admin gives you."),

    /** [OpenedInvite.OtherInstance.signOutLine]: {0} the name and {1} the address of the server this app is signed in to. */
    OTHER_INSTANCE_SIGNS_OUT("Switching signs you out of {0} ({1}) on this device, as Sign out does. Your account and vaults there stay as they are; this device's copy of them is deleted. Sign in there again to come back."),

    /**
     * [OpenedInvite.OtherInstance.signOutLine] when this device set "New devices must be linked" on for the account:
     * {0} the name and {1} the address of the server this app is signed in to.
     */
    OTHER_INSTANCE_SIGNS_OUT_LINK_REQUIRED("Switching signs you out of {0} ({1}) on this device, as Sign out does, and deletes this device's copy. This account has “New devices must be linked” on, so signing in here again won't bring it back by itself: another of your devices has to link this one, or you recover the account with your recovery kit."),

    /**
     * [OpenedInvite.OtherInstance.signOutLine] when this device does not know whether "New devices must be linked" is on
     * (the server serves no read of it): {0} the name and {1} the address of the server this app is signed in to.
     */
    OTHER_INSTANCE_SIGNS_OUT_LINK_UNKNOWN("Switching signs you out of {0} ({1}) on this device, as Sign out does, and deletes this device's copy. If this account has “New devices must be linked” on, signing in here again won't bring it back by itself: another of your devices has to link this one, or you recover the account with your recovery kit."),

    /** [SignOutCheck.line]: {0} how many changes made on this device were not sent. */
    SIGN_OUT_UNSENT_LOST("{0} changes on this device haven't synced yet. If you continue, they're lost."),
    SIGN_OUT_UNSENT_LOST_ONE("1 change made on this device hasn't been sent yet. Signing out deletes this device's copy, and it is lost. You can try sending it first."),

    /** [SignOutCheck.line] while the vault is locked. */
    SIGN_OUT_UNSENT_UNKNOWN("andvari can't tell while it's locked whether changes on this device haven't synced yet. Unlock first to see. If you continue, any that haven't are lost."),

    /** [SignOutCheck.heldLine]: the sign-out also removes the 1 vault kept here under Recently removed, with its parked changes. */
    SIGN_OUT_HELD_LOST_ONE("Signing out also removes the vault kept here under Recently removed, with any changes waiting in it."),

    /** [SignOutCheck.heldLine]: {0} how many vaults kept here under Recently removed the sign-out also removes, with their parked changes. */
    SIGN_OUT_HELD_LOST("Signing out also removes the {0} vaults kept here under Recently removed, with any changes waiting in them."),

    /** [SignOutCheck.heldLine] where the held count cannot be told (and the copy can be opened): the vaults kept here under Recently removed, if any, go with the sign-out. */
    SIGN_OUT_HELD_UNKNOWN("andvari can't tell whether vaults are kept here under Recently removed. Signing out also removes any that are, with any changes waiting in them."),

    /** [DeletionScreen.countLines]: 1 change made on this device has not synced; deleting the account removes it. */
    DELETION_UNSENT_ONE("1 change on this device hasn't synced."),

    /** [DeletionScreen.countLines]: {0} changes made on this device have not synced; deleting the account removes them. */
    DELETION_UNSENT("{0} changes on this device haven't synced."),

    /** [DeletionScreen.countLines]: 1 vault kept here under Recently removed, with its parked changes; deleting the account removes it. */
    DELETION_HELD_ONE("1 vault is kept on this device under Recently removed, with any changes waiting in it."),

    /** [DeletionScreen.countLines]: {1} how many vaults are kept here under Recently removed, with their parked changes ({0} is the unsent count, not shown here). */
    DELETION_HELD("{1} vaults are kept on this device under Recently removed, with any changes waiting in them."),

    /** [DeletionScreen.countLines], in the held slot where the held count cannot be told; DELETION_COUNTS_CLOSE always follows it. */
    DELETION_HELD_UNKNOWN("andvari can't tell whether vaults are kept on this device under Recently removed, with any changes waiting in them."),

    /** [DeletionScreen.countLines]: after the counts, when either is above 0. */
    DELETION_COUNTS_CLOSE("Deleting the account removes them from this device without sending anything."),

    /**
     * [SignOutCheck.line] while the vault is locked, where the copy is stopped at a jump of the server's change counter:
     * this device cannot count what the server does not have.
     */
    RESTORED_UNSENT_UNKNOWN("While the vault is locked, andvari can't tell how many changes here the server doesn't have. Unlock first to see how many, and to make a backup file."),

    /**
     * [SignOutCheck.line] over a stopped copy, and [ForgetServerCheck.countLine] over any copy, stopped or not: {0} changes
     * made on this device that the server does not have, which go with this device's copy.
     */
    RESTORED_UNSENT_MANY("{0} changes made on this device aren't on the server. They go with this device's copy."),

    /** As [RESTORED_UNSENT_MANY], for one change, over any copy too. */
    RESTORED_UNSENT_ONE("1 change made on this device isn't on the server. It goes with this device's copy."),

    /** [SignOutCheck.sendFirstLabel]: the button. */
    SIGN_OUT_SEND_FIRST("Sync first"),

    /** [SendFirstResult.NOT_ALL_SENT]. */
    SIGN_OUT_SEND_FIRST_FAILED("Not every change could be sent. The ones that weren't are still only on this device."),

    /**
     * [SignOutCheck.unopenableLine]: the sign-out's confirmation where this device holds the account's own copy and its
     * opening failed, so no backup file can be made of it.
     */
    SIGN_OUT_COPY_UNOPENABLE("andvari can't open this device's copy of your vault, so it can't make a backup file. Signing out deletes that copy, with any changes in it that haven't been sent yet."),

    /** [SignOutCheck.tryAgainLabel]: the first answer of that confirmation, which tries the opening again. */
    SIGN_OUT_UNOPENABLE_TRY_AGAIN("Try again"),

    /** [SignOutCheck.deleteCopyLabel]: the second answer of that confirmation, which signs out and deletes the copy. */
    SIGN_OUT_UNOPENABLE_DELETE("Sign out and delete the copy"),

    /** [PlainResult.UNSENT_NOT_CONFIRMED], [ServerResult.UNSENT_NOT_CONFIRMED]. */
    UNSENT_NOT_CONFIRMED("You're still signed in. Some changes may not have been sent, so signing out needs you to confirm that they will be lost."),

    /**
     * [AccountSnapshot.restoredStop], first: this device's copy stopped at a jump of the server's change counter, as after
     * a restore of the server from an earlier backup.
     */
    RESTORED_STOPPED("This server looks as if it was restored from an earlier backup, so andvari stopped using it on this device and took none of its items."),

    /**
     * [AccountSnapshot.restoredStop], second, and [SignOutCheck.restoredLine]: what to do before the sign-out that ends
     * the stop.
     */
    RESTORED_KEEP_SAVES("This device may hold saves the server no longer has. To keep them, make a backup file before you sign out; it holds your items and the files you added here, but not files it would have to fetch from the server. Then sign out and sign in again to see what the server holds."),

    /**
     * [AccountSnapshot.restoredStop], third.
     */
    RESTORED_ASK_OPERATOR("If nobody told you about a restore, ask the operator before you sign out: the server may be misbehaving."),

    /**
     * [KeepOffCheck.line] while the vault is open: asked on a computer before "Keep me signed in" goes off while its copy is
     * stopped at a jump of the server's counter.
     */
    RESTORED_KEEP_OFF_OPEN("Turning this off deletes this computer's copy, with saves the server may no longer have. To keep them, make a backup file first. It holds your items and the files you added here."),

    /** [KeepOffCheck.line] while the vault is locked, as [RESTORED_KEEP_OFF_OPEN]. */
    RESTORED_KEEP_OFF_LOCKED("Turning this off deletes this computer's copy, with saves the server may no longer have. To keep them, cancel, unlock and make a backup file first."),

    /**
     * [ForgetServerCheck.restoredLine]: what to do before "Forget this server" ends the stop of a copy stopped at a jump of
     * the server's counter.
     */
    RESTORED_KEEP_SAVES_FORGET("This device may hold saves the server no longer has. To keep them, make a backup file before you forget this server; it holds your items and the files you added here, but not files it would have to fetch from the server. Then sign in again to see what the server holds."),

    /**
     * [ForgetServerCheck.restoredLine] over a copy that is not stopped at a jump of the server's counter, where the forgetting
     * would delete changes not sent (or cannot tell) and the kept account's vault is open there, so a backup file can be
     * made first with the button drawn under it.
     */
    FORGET_UNSENT_KEEP_BACKUP("To keep most of the changes that haven't synced, export a backup first with the button below. Forgetting this server then deletes everything this device keeps for it."),

    /**
     * [ForgetUnknownDeletion.restoredLine]: what to do before an account is forgotten on this device after a deletion whose
     * outcome is not known, over a copy stopped at a jump of the server's counter; the server's pin stays.
     */
    RESTORED_KEEP_SAVES_FORGET_ACCOUNT("This device may hold saves the server no longer has. To keep them, make a backup file before you forget this account here; it holds your items and the files you added here, but not files it would have to fetch from the server."),

    /**
     * The sentence of [Trouble.SERVER_STOPPED]: an ask answered after this device's copy stopped at a jump of the server's
     * counter. For an ask that writes more than once, an earlier write may already have reached the server, and the
     * device cannot tell; so the line claims neither.
     */
    RESTORED_NOT_ASKED("andvari stopped using this server here before this was finished. Sign out and sign in again, then check whether it was done, and do it again if it wasn't."),

    /**
     * [io.silencelen.andvari.core.app.ExportView.offlineNote] on the backup screen of a copy stopped at a jump of the
     * server's counter, in place of the line that the server could not be reached. Not worded and not approved: a gloss of
     * what the line must say (that the backup holds this device's copy as it is now, saves the server may no longer have
     * included, and that attached files are not fetched from a stopped server).
     */
    RESTORED_EXPORT_NOTE("andvari stopped using this server on this device, so this export is this device's copy as it is now, with changes the server may no longer have. Attached files it would have to fetch from the server aren't included."),

    /**
     * [CodeResult.REQUEST_CANCELLED]: the right code for a request the server ended before its mailed code was typed.
     * The server ends one after a master password change, a switch of the recovery setting to private or a recovery,
     * and when whoever runs the server marks it as restored, which cancels open requests whether or not a restore
     * happened. The sentence names each of these causes. No values.
     */
    ASSIST_REQUEST_CANCELLED("This request was canceled because your master password or recovery setting changed, the account was recovered, or whoever runs the server canceled its open requests. If you still need help, ask again."),

    /**
     * [EntryScreen.OperatorHelp.endedLine], at [OperatorHelpStage.VETOED]: the server answers "vetoed" for a request a
     * signed-in device of the account refused, for one it ended itself because the master password or the recovery
     * setting changed, and for one ended by whoever runs the server; the device cannot tell which, so the line is true of
     * every cause. It names no restore. No values.
     */
    ASSIST_REQUEST_ENDED("This request was ended: one of the account's signed-in devices canceled it, its master password or recovery setting changed, or the server's admin ended it. If that wasn't you, tell the server's admin. You can ask again."),

    /**
     * [ReplacePasswordResult.REQUEST_ENDED]: the commit of a new master password after the operator's answer was opened
     * on this device, refused because the request can no longer be finished: it ran out of time or was used, or whoever
     * runs the server ended it. Nothing was changed. It names no restore. No values.
     */
    ASSIST_ANSWERED_REQUEST_ENDED("This request can no longer be finished, so nothing was changed. Start again with a new request."),

    /** [TwoStepResult.PASSWORD_NEEDED]. */
    TWO_STEP_PASSWORD_NEEDED("To turn two-step sign-in off, or to get a new key for your authenticator app, enter your master password as well as the current code."),

    /** [TwoStepResult.TOO_MANY_TRIES]: the wait is the app's to show from the retry time. */
    TWO_STEP_TOO_MANY_TRIES("Too many wrong master passwords or codes. Wait a while, then try again."),

    /** [RecoveryScreen.notReadLine]. */
    RECOVERY_REQUESTS_NOT_READ("This device couldn't load the reset requests for this account, so an empty list doesn't mean nobody asked. Try again."),

    /**
     * [EntryScreen.CheckAccount.compareLine]: in the command-line tool's sense. It replaces
     * [RECOVERY_CHECK_ACCOUNT_ID] on that screen.
     */
    RECOVERY_CHECK_ACCOUNT_KIT("Check that this account ID matches the one on your recovery kit, or in an andvari email older than this request. If it doesn't, stop. If you have neither, ask your admin."),

    /** [EntryScreen.CheckAccount.confirming]: the second step of "it is the same", so one tap cannot pass the comparison. */
    RECOVERY_CHECK_ACCOUNT_CONFIRM("It's the same"),

    /** [AccountPrompt.RecoveryRequest.rowLine]: {0} when it was asked, {1} the kind of device the server says, {2} when the wait ends. */
    RECOVERY_REQUEST_DETAILS("Asked on {0}, from a device the server says is {1}. The wait ends on {2}. After that, your admin will be asked to help whoever made this request set a new master password for this account. If it wasn't you, cancel it now."),

    /** [RecoveryRequestRow.answered]. */
    RECOVERY_REQUEST_ANSWERED("The server's admin has already answered this request, so whoever made it can set a new master password now. If it wasn't you, cancel it now."),

    /** [RecoveryRequestRow.holdCutShort]. */
    RECOVERY_REQUEST_HOLD_CUT_SHORT("The server says this request's wait ends sooner than the 7 days every request must wait. If it wasn't you, cancel it and tell your admin."),

    /** [RecoveryRequestRow.cancelNotTaken]. */
    RECOVERY_REQUEST_CANCEL_NOT_TAKEN("The server said this request was canceled, but it still lists it. Try again, and tell the server's admin."),

    /** [AccountPrompt.RecoveryRequest.unreadable]. */
    RECOVERY_REQUEST_UNREADABLE("The server says someone asked its admin to reset this account, but this device couldn't read the request. Open Settings → Recovery to see it and cancel it, and tell the server's admin."),

    /**
     * [AccountPrompt.RecoveryRequest.unreadableLine] on a copy stopped at a jump of the server's change counter, with no
     * button under it (its Settings that ask the server are hidden). Its start is
     * [RECOVERY_REQUEST_UNREADABLE]'s.
     */
    RECOVERY_REQUEST_UNREADABLE_STOPPED("The server says someone asked the operator to reset this account, but this device couldn't read the request, so it can't cancel it. Ask the operator to stop it."),

    /**
     * [AccountPrompt.RecoveryRequest.unreadableLine] on a stopped copy where a request this device could read is listed
     * beside the one it could not read.
     */
    RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE("The server also lists a request this device couldn't read, so it can't cancel that one. Ask the operator to stop it."),

    /** [AccountPrompt.RecoveryRequest.wasMe]: the alert's second button. */
    RECOVERY_REQUEST_WAS_ME("This was me"),

    /** [MoveStop.line]: {0} the new vault's name, {1} the old vault's name, {2} items copied, {3} items in all. */
    MOVE_STOPPED("The move didn't finish: {2} of {3} items are copied into “{0}”, and everything is still in “{1}”. Move everything again to carry on."),

    /**
     * [MoveStop.line] at [MoveStage.DELETE_OLD_VAULT] when the old vault's delete was sent and the server has not
     * confirmed it: the same placeholders as [MOVE_STOPPED].
     */
    MOVE_DELETE_UNCONFIRMED("The move didn't finish: {2} items are in “{0}” and its members are added, but the server hasn't confirmed the deletion of “{1}”, which can't be changed now or taken back. Choose Finish the move to carry on."),

    /**
     * [MoveStop.line] at [MoveStage.DELETE_OLD_VAULT] when the delete of a new vault an earlier try made (it holds only
     * copies) was sent and the server has not confirmed it: the same placeholders as [MOVE_STOPPED].
     */
    MOVE_DISCARD_UNCONFIRMED("The move didn't finish: the new vault an earlier try made holds only copies and the server hasn't confirmed its deletion, but everything is still in “{1}”. Move everything again to carry on."),

    /** [MoveStop.line]: the half-made vault of an earlier try could not be read, so nothing was deleted; {1} the old vault. */
    MOVE_DISCARD_UNREAD("The move didn't finish: andvari couldn't read the new vault an earlier try made, so it didn't delete it and can't say what's in it. Everything is still in “{1}”. Move everything again to carry on."),

    /**
     * [MoveStop.line] at [MoveStage.DELETE_OLD_VAULT] when a change this device signed for the old vault, or for a vault an
     * earlier try made, waits and is not the move's own (the person's own deletion of it waits for their word; another
     * change goes out with the next sync): the move does not send it. The same placeholders as [MOVE_STOPPED].
     */
    MOVE_OTHER_CHANGE_WAITING("The move didn't finish: a change you made on this device to “{1}” or to the new vault an earlier try made is waiting to be sent (if it's your deletion of that vault, it waits for your answer). Everything is still in “{1}”. Once that's settled, move everything again to carry on."),

    /**
     * [MoveStop.line]: the vault an earlier try made is frozen on this device, so it was not deleted. The same placeholders as
     * [MOVE_STOPPED]. No longer handed by the shared code: such a vault is kept with a note ([MOVE_HALF_MADE_FROZEN]) and
     * the move goes on; the key stays for the apps that still name it.
     */
    MOVE_DISCARD_FROZEN("The move didn't finish: andvari found a problem with the new vault an earlier try made, so it's read-only on this device and andvari didn't delete it. Everything is still in “{1}”."),

    /** [MoveStop.line]: the old vault froze while the move's deletion of it waited; nothing more is sent. The same placeholders as [MOVE_STOPPED]. */
    MOVE_OLD_VAULT_FROZEN("The move didn't finish: andvari found a problem with “{1}”, so it's read-only on this device and andvari won't delete it. The {2} items copied into “{0}” stay there."),
    MOVE_OLD_VAULT_FROZEN_ONE("The move stopped: “{1}” has a history with two versions that can't both be true, so it's read-only on this device, and andvari won't send its deletion. The item copied into “{0}” stays there."),

    /** [MoveNote]: {0} the half-made vault's name, {1} how many items in it the move did not make. */
    MOVE_HALF_MADE_KEPT("andvari kept “{0}”, the new vault an earlier try of this move made, because it holds {1} items the move didn't make. It stays a vault of its own, with everyone who has it. Check it, and delete it if you don't need it."),
    MOVE_HALF_MADE_KEPT_ONE("“{0}”, the new vault an earlier try of this move made, holds 1 item the move didn't make, so andvari didn't delete it. It stays a vault of its own, with everyone who has it."),

    /** [MoveNote]: {0} the half-made vault's name; this device kept no record of what the move made in it. */
    MOVE_HALF_MADE_KEPT_CANNOT_TELL("andvari kept “{0}”, the new vault an earlier try of this move made, because it can't tell whether it holds only the move's copies. It stays a vault of its own, with everyone who has it. Check it, and delete it if you don't need it."),

    /** [MoveNote], after the line above, where the move removes a member who has that vault: {0} its name; [MoveNote.member] names them. */
    MOVE_HALF_MADE_KEPT_MEMBER_HOLDS("The person this move removes can still open “{0}” and everything in it, copies of the old vault's items included. Delete “{0}” or remove them from it."),

    /** [MoveNote]: {0} the half-made vault's name; it is frozen on this device, so the move kept it and went on with a new vault. */
    MOVE_HALF_MADE_FROZEN("andvari found a problem with “{0}”, the new vault an earlier try of this move made, so it's read-only on this device. andvari didn't delete it and sends nothing of it from here. It stays a vault of its own, with everyone who has it, and this move made a new one."),

    /** [MoveNote], after [MOVE_HALF_MADE_FROZEN], where the move removes a member who has that vault: {0} its name; [MoveNote.member] names them. */
    MOVE_HALF_MADE_FROZEN_MEMBER_HOLDS("The person this move removes can still open “{0}” and everything in it, copies of the old vault's items included. Because “{0}” is read-only on this device, it can't be deleted from here, and they can't be removed from it here."),

    /** [MoveNote] and [MoveStoredNotice.keptBesideLines]: {0} how many, {1} the new vault's name. */
    MOVE_KEPT_BESIDE_CHANGED("{0} earlier copies the move made in “{1}” were changed there since, so andvari didn't delete them. Each stands beside its newer copy."),
    MOVE_KEPT_BESIDE_CHANGED_ONE("1 earlier copy the move made in “{1}” was changed there since, so andvari didn't delete it. It stands beside its newer copy."),
    MOVE_KEPT_BESIDE_NO_REVISION("andvari didn't delete {0} earlier copies the move made in “{1}”: it doesn't know which version the move made. Each stands beside its newer copy."),
    MOVE_KEPT_BESIDE_NO_REVISION_ONE("andvari didn't delete 1 earlier copy the move made in “{1}”: it doesn't know which version the move made. It stands beside its newer copy."),
    MOVE_KEPT_BESIDE_REFUSED("andvari didn't delete {0} earlier copies the move made in “{1}”, because the server refused it. Each stands beside its newer copy."),
    MOVE_KEPT_BESIDE_REFUSED_ONE("andvari didn't delete 1 earlier copy the move made in “{1}”, because the server refused it. It stands beside its newer copy."),

    /** [MoveStoredNotice.deletedThereLine]: {0} how many, {1} the new vault's name. Never "you deleted": another member may have. */
    MOVE_STORED_DELETED_THERE("{0} items were deleted in “{1}” after their copy was made, so they weren't copied again."),
    MOVE_STORED_DELETED_THERE_ONE("1 item was deleted in “{1}” after its copy was made, so it wasn't copied again."),

    /** [MoveEverythingScreen.oldVaultKept] and [MoveFinished.line] for [MoveKept.SOURCE_STAYS]. */
    MOVE_KEPT_SOURCE_STAYS("andvari can't verify what's in the old vault, so it stays as it is. Remove it from this device when you're done."),

    /** The same for [MoveKept.MEMBER_CANNOT_BE_ADDED]: the members named are those with [MoveMemberRow.canBeAdded] false. */
    MOVE_KEPT_NOT_ADDED("Some people can't be added to the new vault from this device, so the old vault is kept, and they can still open it. Connect with them here first."),

    /** The same for [MoveKept.UNREADABLE_ITEMS]: {0} the number of items this device cannot read. */
    MOVE_KEPT_UNREADABLE("{0} items in this vault can't be read on this device, so they weren't copied. The old vault is kept so that they aren't lost."),

    // ---- the check before a large copy (spec 03 §14.4; design §3.13 "the app checks first and says so") ----

    /** [io.silencelen.andvari.core.app.content.SpaceCheck.line] on storage: {0} the account's storage limit, {1} how much more the copy needs (sizes as "25 MB"). */
    SPACE_SHORT_BYTES("This didn't start: it needs {1} more space than your account has on this server, whose limit is {0}. To make room, delete items you no longer need and then delete them forever from the trash, or ask the operator to raise the limit."),

    /** The same on the item count: {0} the account's item limit, {1} how many items over it the copy would go. */
    SPACE_SHORT_ITEMS("This didn't start: it would go {1} items over your account's limit of {0} items on this server. Delete items you no longer need, or ask the operator to raise the limit."),

    /** The same on owned shared vaults: {0} the account's limit, which it has reached, so no new vault can be made. */
    SPACE_SHORT_VAULTS("This didn't start: your account already owns {0} shared vaults, the most this server allows, so a new one can't be made. Delete one you no longer need, or ask the operator to raise the limit. A vault you delete still counts until it can no longer be restored."),

    // ---- what a lock cut short, said once at the next unlock ([io.silencelen.andvari.core.app.content.LockCut]) ----

    /** {0} the vault copied from, {1} the vault copied into, {2} items copied at least, {3} items in all. */
    LOCK_CUT_COPY("andvari locked while copying the items of “{0}” into “{1}”. At least {2} of {3} were copied, and maybe a few more. Copy them again for the rest: andvari copies only what isn't there yet. An item that changed after it was copied may end up twice, the newer version beside the older."),

    /** {0} the item, {1} the vault it was being moved into. */
    LOCK_CUT_MOVE("andvari locked while “{0}” was being moved into “{1}”, so the move may not have finished. Check both vaults, and move it again if it's still where it was."),

    /** {0} the item, {1} the vault it was being copied into. */
    LOCK_CUT_COPY_ITEM("andvari locked while “{0}” was being copied into “{1}”, so it may not have been copied. Check “{1}”, and copy it again if it isn't there."),

    /** {0} the item. */
    LOCK_CUT_DELETE("andvari locked while “{0}” was being deleted, so it may still be there. Check, and delete it again if it is."),

    /** {0} the file's name. */
    LOCK_CUT_FILE("The file “{0}” wasn't added: andvari locked while it was being added. Add it again."),

    /** {0} the item. */
    LOCK_CUT_RESTORE("andvari locked while “{0}” was being restored from the trash, so it may not have been. Check the vault and the trash, and restore it again if it's still in the trash."),

    /** {0} the item. */
    LOCK_CUT_VERSION("The earlier version of “{0}” wasn't put back: andvari locked first. Put it back again from the item's history."),

    /** {0} the item an editor held work not saved yet for when a lock closed it. */
    LOCK_CUT_EDIT("andvari locked while you were editing “{0}”, so the changes you hadn't saved weren't kept."),

    /** An editor of a new item that held something when a lock closed it; one, named or told from the record at rest. */
    LOCK_CUT_NEW_ITEM("andvari locked while you were adding an item, so it wasn't saved."),

    /** {0} editors of new items that held something when a lock closed them (more than one). */
    LOCK_CUT_NEW_ITEMS("andvari locked while you were adding {0} items, so they weren't saved."),

    // What a lock cut short in an earlier run of the app, told from the record this device keeps of it, which holds
    // kinds and numbers and no name ([io.silencelen.andvari.core.app.content.UnsavedAtLock]).

    /** One save a lock overtook before andvari was last closed; no item is named. */
    UNSAVED_AT_REST_ONE("A change you made on this device before andvari was last closed wasn't saved: andvari locked first, and this device no longer knows which item it was. Make it again."),

    /** {0} saves a lock overtook before andvari was last closed; no item is named. */
    UNSAVED_AT_REST("{0} changes you made on this device before andvari was last closed weren't saved: andvari locked first, and this device no longer knows which items they were. Make them again."),

    /** A move a lock cut short before andvari was last closed; no item and no vault is named. */
    LOCK_CUT_MOVE_AT_REST("Before andvari was last closed, it locked while an item was being moved into another vault, so the move may not have finished. Check your vaults: this device no longer knows which item it was."),

    /** A copy of one item a lock cut short before andvari was last closed; no item and no vault is named. */
    LOCK_CUT_COPY_ITEM_AT_REST("Before andvari was last closed, it locked while an item was being copied into another vault, so it may not have been copied. Check your vaults: this device no longer knows which item it was."),

    /** A delete a lock cut short before andvari was last closed; no item is named. */
    LOCK_CUT_DELETE_AT_REST("Before andvari was last closed, it locked while an item was being deleted, so it may still be there. Check your vaults: this device no longer knows which item it was."),

    /** A file a lock took while it was being added, before andvari was last closed; no file is named. */
    LOCK_CUT_FILE_AT_REST("Before andvari was last closed, a file wasn't added to an item: andvari locked while it was being added, and this device no longer knows which file it was. Add it again."),

    /** A restore from the trash a lock cut short before andvari was last closed; no item is named. */
    LOCK_CUT_RESTORE_AT_REST("Before andvari was last closed, it locked while an item was being restored from the trash, so it may not have been. Check the vault and the trash: this device no longer knows which item it was."),

    /** An earlier version not put back because a lock came first, before andvari was last closed; no item is named. */
    LOCK_CUT_VERSION_AT_REST("Before andvari was last closed, an earlier version of an item wasn't put back: andvari locked first, and this device no longer knows which item it was. Put it back again from the item's history."),

    /** An editor that held work not saved yet when a lock closed it, before andvari was last closed; no item is named. */
    LOCK_CUT_EDIT_AT_REST_ONE("Before andvari was last closed, it locked while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."),

    /** {0} such editors, before andvari was last closed; no item is named. */
    LOCK_CUT_EDIT_AT_REST("Before andvari was last closed, it locked while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."),

    /** A held vault's line when this account, its owner, deleted it. {0} until when this device keeps the copy (a sentence). */
    HELD_DELETED_BY_YOU("You deleted this vault. {0}"),

    /** A held vault's line when this account, its owner, deleted it and its grace ended. {0} as above. */
    HELD_PURGED_BY_YOU("You deleted this vault for good. {0}"),

    /** {0} the item. Said once, at the next read of the trash after a restore the server answered as done. */
    TRASH_RESTORE_NOT_DONE("The server said “{0}” was restored, but it's in the trash again, so the restore didn't happen. Restore it again."),

    /** {0} the item. Said once, at the next read of the trash after a delete for good the server answered as done. */
    TRASH_PURGE_NOT_DONE("The server said “{0}” was deleted for good, but it's still in the trash, so it wasn't. Delete it forever again."),

    /**
     * {0} the item. Said once, at the next read of the trash, when an item restored or deleted for good on this device
     * is in the trash again after a later deletion (another device or member): no one is blamed.
     */
    /** Said when a change to a vault whose deletion is signed and waiting is refused before anything is sealed. */
    VAULT_CLOSED_DELETION_WAITING("This vault's deletion is waiting for the server, so nothing can be added or changed in it here until its move is finished. You can still copy items out."),

    /**
     * NEW. Said when a change to a vault is refused because a change of it waits on this device that this device cannot
     * read, which may be its signed deletion (a move of everything): this device cannot tell, so it holds the vault as if.
     */
    VAULT_CLOSED_DELETION_MAY_BE_WAITING("A change to this vault is waiting for the server, and andvari can't tell whether it's the vault's deletion. Until its move is finished, nothing can be added or changed in it here. You can still copy items out."),

    TRASH_IN_AGAIN("In the trash again: “{0}”, deleted again after your change, on another device or by another member."),

    /** After a restore of an earlier version that left out the one file the version named (the server no longer holds it for this account). {0} the item. */
    VERSION_RESTORE_FILE_LEFT_OUT("Restored that version of “{0}” without its attached file: the server no longer holds it for you."),

    /** The same after every other restore of an earlier version that left files out. {0} the item, {1} how many were left out. */
    VERSION_RESTORE_FILES_LEFT_OUT("Restored that version of “{0}” without {1} of its attached files: the server no longer holds them for you."),

    /**
     * §6.3, §6.7: a link carries the name its account goes by, as the person chose it, and the server serves no account
     * its own name; on a device where the account was not made, the name is asked for before a link is made or answered.
     */
    LINK_NAME_NEEDED("This device doesn't know the name your account goes by in links, because the account was made on another device. Type the name people you connect with will see."),

    /**
     * After an action that proves the master password: the server refused the proof, although the password opened this
     * account on this device, and this session does not know that the server's keys differ. Never a wrong password.
     */
    SERVER_REFUSED_PROOF("The server didn't accept your master password, even though it opens your account on this device. Your password is right. If this keeps happening, sign in again."),

    /** Spec 01 §7: a sign-in on a device that keeps this account, where the key the server's copy opened is not that account's. */
    SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE("This server's security details for your account don't match what this device knows, so nothing was opened or changed. Ask the server's admin what changed. If you're sure the server is right, sign out here and sign in again. Sign-out shows first how many unsent changes would be lost."),

    /** Spec 01 §7: after a sign-in over a copy this device kept sealed under another master password than the one typed. */
    SIGNED_IN_COPY_FOLLOWS_SERVER("This device's copy was locked with a different master password. It now uses your current one, the one you just typed."),

    /** `400 escrow_wrong_form` at registration: no account was made. */
    REGISTER_ESCROW_WRONG_FORM("The server no longer takes the recovery copy this version of andvari makes, so no account was made. Update andvari, then create your account again."),

    /** §8.2 step 6: the fingerprint or face prompt that would approve a new device was cancelled. */
    DEVICE_APPROVAL_CANCELLED("Nothing was approved. The new device is still waiting: you can approve it again."),

    /** The name typed for this account's links is not one a link can carry. Nothing was kept. */
    LINK_NAME_NOT_A_NAME("That name can't go in a link. Keep it to 64 characters or fewer (fewer with accents or other scripts), with no invisible characters and no space at the start or end."),

    /** §8.2: a device link whose pickup this device did not take, because it keeps another account's session. */
    DEVICE_LINK_ANOTHER_SESSION_KEPT("Nothing was linked, because this device already keeps another account. Sign out of it first (it says how many changes haven't synced, and they're lost), then start a new link from your other device."),

    /** "Ask the operator for help": the quiet line that opens the mailbox value's field. */
    ASSIST_MAILBOX_VALUE_LINE("Have a value from an email about a request you didn't make?"),

    /** The mailbox value's field, once its line was opened. */
    ASSIST_MAILBOX_VALUE_FIELD("Value from the email"),

    /** §8.2 step 6: the approval of a new device came after the link's time ran out. */
    DEVICE_APPROVAL_LINK_EXPIRED("Nothing was approved: the link ran out of time first. Start a new link from this device."),

    /** A move whose deletion was stored outside it carried the person's own waiting deletions. {0} how many, {1} the new vault. */
    MOVE_STORED_DELETIONS_CARRIED("{0} items you had deleted in the old vault were deleted in “{1}” too. Each is in “{1}”'s trash for 30 days, where you can restore it."),
    MOVE_STORED_DELETIONS_CARRIED_ONE("1 item you had deleted in the old vault was deleted in “{1}” too. It is in “{1}”'s trash for 30 days, where you can restore it."),

    /**
     * A move whose deletion was stored outside it did NOT carry some of the person's own waiting deletions
     * ([MoveStoredNotice.keptLine]): the copy in the new vault was changed since the move made it, or the server refused
     * its deletion. {0} how many, {1} the new vault.
     */
    MOVE_STORED_DELETIONS_KEPT("{0} items you had deleted in the old vault are still in “{1}”, because andvari couldn't be sure nobody changed them after the move. Delete them in “{1}” yourself if you still want them gone."),
    MOVE_STORED_DELETIONS_KEPT_ONE("1 item you had deleted in the old vault is still in “{1}”: andvari deletes a copy there only when it can be sure nobody changed it after the move, and it couldn't be sure of this one. Delete it in “{1}” yourself if you still want it gone."),

    /** The mailbox value's field holds text that is not a value's form: nothing was sent. */
    ASSIST_NOT_A_MAILBOX_VALUE("That isn't a code from that email. It's 16 letters and digits, in four groups of four. Check it, or empty the field to ask without it."),

    /**
     * A recovery with the kit stopped before anything was committed because this device keeps another account (at another
     * server, or one this device must sign out first): [KitScanResult.ANOTHER_ACCOUNT_KEPT],
     * [ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT_NOT_COMMITTED]. Names no account.
     */
    RECOVERY_ANOTHER_ACCOUNT_KEPT("Nothing was changed, because this device already keeps another account. Sign out of it first (it says how many changes haven't synced, and they're lost), then start the recovery again."),

    /** The request's screen, when the operator's answer cannot be used while this device keeps another account ([EntryScreen.OperatorHelp.anotherAccountKept]). */
    ASSIST_ANOTHER_ACCOUNT_KEPT("andvari can't use the admin's answer while this device keeps another account. Nothing was changed, and your request is kept. Sign out of it first (it says how many changes haven't synced, and they're lost), then look again."),

    /**
     * An address this device knows under another account or key ([LinkDeviceEnd.IDENTITY_FAULT], [LinkPasswordResult.IDENTITY_FAULT],
     * [ReplacePasswordResult.IDENTITY_FAULT], [EntryScreen.OperatorHelp.identityFault], [SignInAnswer.IDENTITY_FAULT],
     * [KitRecoverResult.IDENTITY_FAULT], [CreateAccountResult.IDENTITY_FAULT]): the identity fault a sign-in has.
     */
    IDENTITY_FAULT_ADDRESS_KNOWN("andvari couldn't confirm your account's security details with this server, so nothing was changed on this device. Ask the server's admin what changed."),

    // ---- An address this device knows under an earlier account: "Forget the earlier account on this device" ----

    /** [EarlierAccountKnown.title]: the heading of the refusal that offers the forgetting. */
    REMADE_ACCOUNT_TITLE("This address belongs to another account on this device"),

    /** [EarlierAccountKnown.refusal]: {0} the address, {1} the server's name. */
    REMADE_ACCOUNT_REFUSAL("This device remembers a different account for {0} on {1}, so andvari stopped and nothing was changed."),

    /** [EarlierAccountKnown.ifRemade]: the first possibility, a sentence of its own. */
    REMADE_ACCOUNT_IF_REMADE("Either the account under this address was deleted and made again, and this device still remembers the earlier one."),

    /** [EarlierAccountKnown.ifServer]: the second possibility, a sentence of its own. */
    REMADE_ACCOUNT_IF_SERVER("Or the server isn't giving this device the account it knows: then something is wrong with the server, and nothing should be forgotten."),

    /** [EarlierAccountKnown.howToTell]: how the person tells the two apart. */
    REMADE_ACCOUNT_HOW_TO_TELL("Choose Forget the earlier account on this device only if you, or the server's admin with your knowledge, deleted the account and made it again."),

    /** [EarlierAccountKnown.forgetLabel]: the button that offers the forgetting. Never preselected. */
    REMADE_ACCOUNT_FORGET("Forget the earlier account on this device"),

    /** [EarlierAccountKnown.confirmTitle]: the heading of the second confirmation. */
    REMADE_ACCOUNT_CONFIRM_TITLE("Forget the earlier account?"),

    /** [EarlierAccountKnown.confirmLines], first: {0} the address. */
    REMADE_ACCOUNT_CONFIRM("This device forgets the earlier account under {0}. Nothing changes on the server, and andvari still checks the server as before."),

    /** [EarlierAccountKnown.confirmLines] with a kept copy: {0} the address, {1} the number of its changes not sent (more than one). */
    REMADE_ACCOUNT_CONFIRM_COPY_UNSENT("This device's copy of the old account is deleted, and its {1} changes that never synced are lost."),

    /** [EarlierAccountKnown.confirmLines] with a kept copy and one change not sent: {0} the address. */
    REMADE_ACCOUNT_CONFIRM_COPY_ONE_UNSENT("This device's copy of the old account is deleted, and its 1 change that never synced is lost."),

    /** [EarlierAccountKnown.confirmLines] with a kept copy whose unsent changes this device cannot count: {0} the address. */
    REMADE_ACCOUNT_CONFIRM_COPY_CANNOT_TELL("This device's copy of the old account is deleted. andvari can't tell whether changes made under it have synced. Any that haven't are lost."),

    /** [EarlierAccountKnown.confirmLines] with a kept copy that has nothing waiting: {0} the address. */
    REMADE_ACCOUNT_CONFIRM_COPY_ALL_SENT("This device's copy of the old account is deleted. Every change made under it was synced, so nothing is lost."),

    /** [EarlierAccountKnown.confirmLines] without a kept copy, where that account's signed changes to shared vaults were never sent: {0} the address, {1} how many (more than one). */
    REMADE_ACCOUNT_CONFIRM_SHARED_UNSENT("{1} changes to shared vaults made on this device under the old account never synced. Forgetting deletes them, and they're lost."),

    /** [EarlierAccountKnown.confirmLines] without a kept copy, with one such change: {0} the address. */
    REMADE_ACCOUNT_CONFIRM_SHARED_ONE_UNSENT("1 change to a shared vault made on this device under the old account never synced. Forgetting deletes it, and it's lost."),

    /** [EarlierAccountKnown.confirmLines] without a kept copy where this device cannot count such changes: {0} the address. */
    REMADE_ACCOUNT_CONFIRM_SHARED_CANNOT_TELL("Forgetting deletes the changes to shared vaults made on this device under the old account. andvari can't tell whether they synced: any that didn't are lost."),

    /** [EarlierAccountKnown.confirmLines] where [EarlierAccountKnown.restoredStop], after the line about the copy. */
    REMADE_ACCOUNT_CONFIRM_STOPPED_COPY("That copy goes too, with saves the server may no longer have. To keep them, cancel, open that account on this device with its master password, and make a backup file first."),

    /** [EarlierAccountKnown.confirmLines], last, always. */
    REMADE_ACCOUNT_CONFIRM_ALWAYS("This can't be undone. If the account wasn't deleted and made again, forgetting means this device trusts whatever account the server gives it under this address from now on."),

    /** [EarlierAccountKnown.confirmLabel]: the second confirmation's button. */
    REMADE_ACCOUNT_CONFIRM_FORGET("Forget it"),

    /** [ForgetEarlierResult.FORGOTTEN]: {0} the address. */
    REMADE_ACCOUNT_FORGOTTEN("Done. This device forgot the old account under {0}. Nothing was sent to the server, and andvari still checks it as before. Try again to go on."),

    /** [ForgetEarlierResult.NOTHING_TO_FORGET]: {0} the address. */
    REMADE_ACCOUNT_NOTHING_TO_FORGET("This device doesn't remember an earlier account under {0}, so there was nothing to forget. Nothing changed."),

    /** [ForgetEarlierResult.UNDER_WAY]: {0} the address. */
    REMADE_ACCOUNT_FORGET_UNDER_WAY("Nothing was forgotten: andvari is still doing something on this device that needs the earlier account. Try again in a moment."),

    /** [ForgetEarlierResult.REQUEST_KEPT]: {0} the address. */
    REMADE_ACCOUNT_FORGET_REQUEST_KEPT("Nothing was forgotten: this device keeps a request for the admin's help for this address. Leave that request first (Start again on its screen), then try again."),

    /** [ForgetEarlierResult.ACCOUNT_OPEN]: {0} the address. */
    REMADE_ACCOUNT_FORGET_ACCOUNT_OPEN("Nothing was forgotten: this device still keeps the old account, or holds it as its server's admin account. Sign out of it first, or remove it from this device if it's the admin account, then try again."),

    /** [ForgetEarlierResult.NOT_CONFIRMED]: {0} the address. */
    REMADE_ACCOUNT_FORGET_NOT_CONFIRMED("Nothing was forgotten: what you were asked to confirm has changed since. Read the confirmation again before you choose Forget it."),

    /**
     * [ForgetEarlierResult.ADDRESS_NOW_THE_SERVED_ACCOUNT]: the address came to name here the very account the server serves.
     * Must not say "read it again" (no offer stands). No values.
     */
    REMADE_ACCOUNT_FORGET_ADDRESS_NOW_SERVED("Nothing was forgotten. There's no old account to forget. Try again to go on."),

    /** [NewAccountRememberedNotice.line]: once, at the next sign-in, registration, recovery or link taken under the address after the forgetting. {0} the address. */
    REMADE_ACCOUNT_REMEMBERED("Done. This device now remembers your new account under {0}."),

    /** On the kit screen after a recovery whose session this device did not keep because it keeps another account ([KitScreen.notKeptLine]). */
    KIT_RECOVERED_NOT_KEPT("Your new master password is set, and your old recovery kit no longer works: save this kit now. This device keeps another account, so the recovered account opens here only once that account is signed out on this device."),

    /** On the kit screen after a registration whose session this device did not keep because it keeps another account ([KitScreen.notKeptLine], [CreateAccountResult.ACCOUNT_MADE_NOT_KEPT]). */
    KIT_REGISTERED_NOT_KEPT("Your account was made: save this recovery kit now. This device keeps another account, so the new account opens here only once that account is signed out on this device."),

    /**
     * On the kit screen after a registration whose session this device did not keep because it came to hold its server's
     * operator account meanwhile ([KitScreen.notKeptLine], [CreateAccountResult.ACCOUNT_MADE_OPERATOR_ACCOUNT_HELD]).
     */
    KIT_REGISTERED_OPERATOR_ACCOUNT_HELD("Your account was made: save this recovery kit now. This device holds its server's admin account, so the new account opens here only once that account is removed from this device. Signing it out isn't enough."),

    /**
     * [AppSnapshot.kitWiped] with [KitWipedNotice.unseen], after a recovery: the kit was made while andvari was not on the
     * screen and wiped before it came back. Never "the kit that was on the screen", never "save this kit".
     */
    KIT_WIPED_UNSEEN_AFTER_RECOVERY("Your new master password is set, and your old recovery kit no longer works, but the new kit was hidden before you saw it. Sign in with your new master password and andvari shows you a new kit."),

    /** As [KIT_WIPED_UNSEEN_AFTER_RECOVERY], after a registration. */
    KIT_WIPED_UNSEEN_AFTER_REGISTRATION("Your account was made, but its recovery kit was hidden before you saw it. Sign in and andvari shows you a new kit."),

    /** As [KIT_WIPED_UNSEEN_AFTER_RECOVERY], where this device cannot take the account now; shown with [KitWipedNotice.whyHere]. */
    KIT_WIPED_UNSEEN_AFTER_RECOVERY_NOT_HERE("Your recovery went through while andvari was in the background, and its new recovery kit was taken away before you saw it. Your new master password is set, and your old kit no longer works. This device can't sign in to the account yet: the line below says why. Once it can, signing in shows you a new kit."),

    /** As [KIT_WIPED_UNSEEN_AFTER_RECOVERY_NOT_HERE], after a registration. */
    KIT_WIPED_UNSEEN_AFTER_REGISTRATION_NOT_HERE("Your account was made while andvari was in the background, and its recovery kit was taken away before you saw it. This device can't sign in to it yet: the line below says why. Once it can, signing in shows you a new kit."),

    /** [AppSnapshot.kitWiped] after a recovery: a lock (or the app's close) wiped the kit shown with a refusal. */
    KIT_WIPED_AFTER_RECOVERY("Your recovery kit was hidden to keep it safe, and your old kit no longer works. Sign in with your new master password and andvari will make you a new one."),

    /** [AppSnapshot.kitWiped] after a registration: a lock (or the app's close) wiped the first kit shown with a refusal. */
    KIT_WIPED_AFTER_REGISTRATION("Your account was made, but your recovery kit was hidden to keep it safe. Sign in and andvari will offer you a new one."),

    /**
     * [AppSnapshot.kitWiped] after a recovery, where this device cannot take the account now (another account kept, a
     * fault of the account's identity, its server's operator account held): never "on any device". Shown with
     * [KitWipedNotice.whyHere], the refusal's own line, which says what stands in the way here.
     */
    KIT_WIPED_AFTER_RECOVERY_NOT_HERE("Your recovery kit was hidden to keep it safe, and your old kit no longer works. The next time you sign in with your new master password, andvari will make you a new one. This device can't sign in to it now: the line below says why."),

    /** As [KIT_WIPED_AFTER_RECOVERY_NOT_HERE], after a registration. */
    KIT_WIPED_AFTER_REGISTRATION_NOT_HERE("Your account was made, but your recovery kit was hidden to keep it safe. The next time you sign in to your account, andvari will offer you a new kit. This device can't sign in to it now: the line below says why."),

    /** As [KIT_WIPED_AFTER_RECOVERY], where three wrong entries on the kit's check wiped it. */
    KIT_THREE_WRONG_AFTER_RECOVERY("Those groups didn't match three times, so your recovery kit was taken off the screen, and your old kit no longer works. Sign in with your new master password and andvari will make you a new one."),

    /** As [KIT_WIPED_AFTER_REGISTRATION], where three wrong entries on the kit's check wiped it. */
    KIT_THREE_WRONG_AFTER_REGISTRATION("Your account was made, but those groups didn't match three times, so your recovery kit was taken off the screen. Sign in and andvari will offer you a new one."),

    /** As [KIT_WIPED_AFTER_RECOVERY_NOT_HERE], where three wrong entries on the kit's check wiped it. */
    KIT_THREE_WRONG_AFTER_RECOVERY_NOT_HERE("Those groups didn't match three times, so your recovery kit was taken off the screen, and your old kit no longer works. The next time you sign in with your new master password, andvari will make you a new one. This device can't sign in to it now: the line below says why."),

    /** As [KIT_WIPED_AFTER_REGISTRATION_NOT_HERE], where three wrong entries on the kit's check wiped it. */
    KIT_THREE_WRONG_AFTER_REGISTRATION_NOT_HERE("Your account was made, but those groups didn't match three times, so your recovery kit was taken off the screen. The next time you sign in to your account, andvari will offer you a new kit. This device can't sign in to it now: the line below says why."),

    /**
     * After a registration the server took, whose session this device refused for a fault of the account's identity
     * ([CreateAccountResult.ACCOUNT_MADE_IDENTITY_FAULT]); also the kit screen's line.
     */
    KIT_REGISTERED_IDENTITY_FAULT("Your account was made: save this recovery kit now. What the server answered about it doesn't match what this device knows of this address, so this device keeps nothing of the account. Sign in to it on another device."),

    // ---- a server's policy that forbids the offline copy ----
    // Values of every line below: {0} the changes that could not be sent, {1} the server's name, {2} the changes that may
    // or may not have arrived. [PolicyWipeNotice.lines] gives the opening line, then the "may or may not" line if any.

    /** [PolicyWipeNotice]: every change was sent first. */
    POLICY_COPY_REMOVED_NOTHING_LOST("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Nothing was lost: every change had synced."),

    /** [PolicyWipeNotice]: every change of the removed copy was sent first, and held copies stay (never "nothing was lost" then). */
    POLICY_COPY_REMOVED_ALL_SYNCED("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change in that copy had synced."),

    /**
     * [PolicyWipeNotice]: as [POLICY_COPY_REMOVED_ALL_SYNCED], when changes stay parked with the held copies: every change
     * for the vaults still served had synced, the parked ones did not (the held lines below say them).
     */
    POLICY_COPY_REMOVED_SYNCED_FOR_YOUR_VAULTS("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change for the vaults you still have had synced."),

    /**
     * [PolicyWipeNotice]: nothing is lost, unsure or held, but changes stay parked for vaults still served, each for an
     * item deleted in the meantime: every change had synced except those (the line after it says them).
     */
    POLICY_COPY_REMOVED_SYNCED_EXCEPT_PARKED("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change had synced, except what andvari couldn't send."),

    /** [PolicyWipeNotice]: one change could not be sent. */
    POLICY_COPY_REMOVED_ONE_LOST("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. 1 change that hadn't synced was lost."),

    /** [PolicyWipeNotice]: {0} changes could not be sent. */
    POLICY_COPY_REMOVED_LOST("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. {0} changes that hadn't synced were lost."),

    /** [PolicyWipeNotice]: part of the copy could not be read, so what was lost cannot be told (never "nothing"). */
    POLICY_COPY_REMOVED_CANNOT_TELL("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. andvari couldn't open the copy to send what hadn't synced, so it can't tell whether anything was lost."),

    /**
     * [PolicyWipeNotice]: {0} changes are known to be lost, and more may be: part of what waited (saves kept to be
     * finished, or the copy itself) could not be read. The known number is said, never hidden behind "cannot tell".
     */
    POLICY_COPY_REMOVED_AT_LEAST_LOST("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. At least {0} changes that hadn't synced were lost, and andvari couldn't read everything, so more may be."),
    POLICY_COPY_REMOVED_LOST_AT_LEAST_ONE("{1} doesn't allow a copy of your vault on devices, so andvari removed this device's copy. At least 1 change made here couldn't be sent first, and it is lost. andvari couldn't read everything that waited, so more may be lost."),

    /**
     * [PolicyWipeNotice]: the copy's queue was read and nothing in it is known to be lost, but the saves kept to be
     * finished (a lock cut them short) could not be read, so whether they were lost cannot be told. Not "the copy could
     * not be opened": it was.
     */
    POLICY_COPY_REMOVED_KEPT_UNREAD("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. andvari couldn't read the saves it kept to finish later, so it can't tell whether any were lost."),

    /** [PolicyWipeNotice]: none is known to be lost, and some may or may not have arrived (the next line says how many). */
    POLICY_COPY_REMOVED_NONE_KNOWN_LOST("{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. No change that hadn't synced is known to be lost."),

    /** [PolicyWipeNotice], second line: one change was sent and no answer came in time. */
    POLICY_COPY_REMOVED_UNSURE_ONE("1 change was sent, but no answer came in time: it may or may not have arrived. Check your vault for it."),

    /** [PolicyWipeNotice], second line: {2} changes were sent and no answer came in time. */
    POLICY_COPY_REMOVED_UNSURE("{2} changes were sent, but no answer came in time: they may or may not have arrived. Check your vault for them."),

    /**
     * [PolicyWipeNotice], last line: one "Move everything" this device started was not finished; it stands half-done at
     * the server, and this device's record of it went with the copy, so this device cannot finish it.
     */
    POLICY_COPY_REMOVED_MOVE_UNFINISHED_ONE("1 move to a new vault, started on this device, wasn't finished, and this device can't finish it now. Check both vaults, and move what's left by hand."),

    /** As [POLICY_COPY_REMOVED_MOVE_UNFINISHED_ONE], {3} of them. */
    POLICY_COPY_REMOVED_MOVES_UNFINISHED("{3} moves to a new vault, started on this device, weren't finished, and this device can't finish them now. Check those vaults, and move what's left by hand."),

    /** [PolicyWipeNotice]: after the lines above, 1 held copy stays on this device through the removal. */
    POLICY_COPY_HELD_KEPT_ONE("This device still keeps 1 vault under Recently removed, sealed, for the rest of its 30 days. It opens again only when you unlock while andvari can reach the server."),

    /** [PolicyWipeNotice]: after the lines above, {0} held copies stay on this device through the removal. */
    POLICY_COPY_HELD_KEPT("This device still keeps {0} vaults under Recently removed, sealed, for the rest of their 30 days. They open again only when you unlock while andvari can reach the server."),

    /** [PolicyWipeNotice]: after the held line, 1 change parked with the held copies stays with them, unsent. */
    POLICY_COPY_HELD_UNSENT_ONE("1 change that hadn't synced stays with what's kept, unsent."),

    /** [PolicyWipeNotice]: after the held line, {0} changes parked with the held copies stay with them, unsent. */
    POLICY_COPY_HELD_UNSENT("{0} changes that hadn't synced stay with what's kept, unsent."),

    /**
     * [PolicyWipeNotice]: with no held copy, 1 change parked for a vault still served stays unsent: the item it changed
     * was deleted in the meantime.
     */
    POLICY_COPY_PARKED_DELETED_ONE("1 change made here couldn't be sent, because the item it changed was deleted in the meantime. It stays on this device, unsent."),

    /** As [POLICY_COPY_PARKED_DELETED_ONE], {0} changes. */
    POLICY_COPY_PARKED_DELETED("{0} changes made here couldn't be sent, because the items they changed were deleted in the meantime. They stay on this device, unsent."),

    /**
     * [ServerPolicy.capturesKeptLine]: on a phone, while the server's rules forbid keeping data on it, logins andvari
     * catches are still kept on the phone, sealed, until the person saves or discards them.
     */
    POLICY_CAPTURES_KEPT_SEALED("Your server doesn't allow a copy of your vault on devices, but logins from autofill stay locked on this phone until you save or discard them. Opening them needs your server."),

    /** The content's notice: one login andvari caught could not be read (opened) by the account, so it was removed. */
    CAPTURES_UNREADABLE_REMOVED_ONE("1 login from autofill couldn't be read, so andvari removed it. Save it again if you need it."),

    /** As [CAPTURES_UNREADABLE_REMOVED_ONE], {0} of them. */
    CAPTURES_UNREADABLE_REMOVED_MANY("{0} logins from autofill couldn't be read, so andvari removed them. Save them again if you need them."),

    /** As [CAPTURES_UNREADABLE_REMOVED_ONE], where how many is not known. */
    CAPTURES_UNREADABLE_REMOVED("Some logins from autofill couldn't be read, so andvari removed them. Save them again if you need them."),

    /**
     * The content's notice: one login andvari caught, read and opened, was removed because it waited
     * [SaveQueue.MAX_AGE_MS] from its capture unsaved (in place of [CAPTURES_UNREADABLE_REMOVED_ONE] for that one).
     */
    CAPTURES_TOO_OLD_REMOVED_ONE("1 login from autofill wasn't saved within 30 days, so andvari removed it. If you still need it, sign in to that site again and save it then."),

    /** As [CAPTURES_TOO_OLD_REMOVED_ONE], {0} of them. */
    CAPTURES_TOO_OLD_REMOVED_MANY("{0} logins from autofill weren't saved within 30 days, so andvari removed them. If you still need them, sign in to those sites again and save them then."),

    /**
     * A change the person makes while this device's copy is being removed for the policy (the content's refusal): it
     * was not made, why, and to make it again in a moment. What the person typed stays on the screen.
     */
    SAVE_COPY_BEING_REMOVED("This change wasn't made: your server doesn't allow a copy of your vault on devices, and andvari is removing this device's copy now. Make it again in a moment."),

    /**
     * [io.silencelen.andvari.core.app.content.ContentState.removingLine]: shown with the vault, where the stopped line would
     * be, for as long as this device's copy is being removed for the policy. Not a refusal: nothing was asked for.
     */
    POLICY_COPY_BEING_REMOVED("andvari is removing this device's copy of your vault, because your server doesn't allow a copy on devices. What was waiting here is sent first. You can make changes again in a moment."),

    /**
     * [io.silencelen.andvari.core.app.content.ContentState.removingLine] while the removal's one try waits for the
     * server's card to verify: nothing is counted or removed until then, however long; the copy stays readable and closed
     * for changes. Once the card verifies, the rules are read again, and only rules that still forbid the copy make the
     * try, the removal and the notice.
     */
    POLICY_COPY_REMOVAL_HELD("Your server doesn't allow a copy of your vault on devices, but andvari couldn't verify the server, so the copy stays here, read-only. Once the server checks out, and if its rules still say so, andvari sends what's waiting, removes the copy and tells you what happened."),

    /**
     * [io.silencelen.andvari.core.app.content.ContentState.removingLine] while the removal waits because its run could
     * not finish checking with the server (its read of the rules got no answer, the copy's stop could not be read, or the
     * jump of the server's counter could not be told): nothing is sent, counted or removed; it is tried again at the next
     * opening, start, or read of the rules.
     */
    POLICY_COPY_REMOVAL_UNCHECKED("Your server doesn't allow a copy of your vault on devices, but andvari couldn't finish checking with the server, so the copy stays for now, read-only. andvari tries again next time you open your vault."),

    /** A change the person makes while the removal waits for the server's card ([POLICY_COPY_REMOVAL_HELD]): not made. */
    SAVE_COPY_REMOVAL_HELD("This change wasn't made: your server's rules say this device can't keep a copy of your vault, but andvari couldn't confirm this server is genuine, so the copy stays here, closed for changes. You can still read and copy what's here."),

    /** A change the person makes while the removal waits to check with the server ([POLICY_COPY_REMOVAL_UNCHECKED]): not made. */
    SAVE_COPY_REMOVAL_UNCHECKED("This change wasn't made: your server's rules say this device can't keep a copy of your vault, but andvari couldn't finish checking with the server, so the copy stays here, closed for changes. You can still read and copy what's here."),

    /**
     * A save that was already in this device's copy when its removal began (the policy's one try sends it): it is not
     * said as "not made"; it may or may not arrive, and the notice after the removal says what could not be sent.
     */
    SAVE_IN_POLICY_ATTEMPT("This change was already on its way when andvari began removing this device's copy for your server's rules. It is sent in the one try before the removal, and may or may not arrive: the notice afterwards says what couldn't be sent."),

    /**
     * A change into a shared vault whose deletion stands (a new item, an edit, a deletion, a move or copy into it): the
     * server ended every grant with the deletion, so nothing is taken in on the device. Says that the vault was deleted,
     * that its owner can restore it for a limited time, and that nothing can be saved into it until then; no day and no
     * name of the owner.
     */
    SAVE_VAULT_DELETED("This vault was deleted. Its owner can restore it for a while, and until then nothing can be saved in it."),

    /**
     * [AppSnapshot.closedForPolicy]: the server's policy as kept on this device cannot be read, so this device's copy
     * stays closed (not opened, not deleted) until the policy has been read from the server again; nothing is lost.
     */
    POLICY_UNREADABLE_COPY_CLOSED("This device's copy stays closed for now: andvari can't read what this device kept of your server's rule about copies. It opens again once andvari reads the rule from the server."),

    /**
     * [LockedScreen.keysAtServerLine]: under a server policy that forbids keeping data on the device, this device keeps
     * no key that opens the account, so every unlock asks the server, and there is no unlock while it cannot be reached.
     */
    UNLOCK_KEYS_AT_SERVER("Your server doesn't allow a saved copy of your vault on devices, so andvari needs your server to unlock. While it can't be reached, andvari can't unlock. Nothing on this device is removed."),

    /**
     * [LockedScreen.endLine]: the server ended this session while its rules keep the account's keys at the server, so no
     * password opens anything on this device. Must claim no copy. No values.
     */
    SIGNED_OUT_KEYS_AT_SERVER("The server signed this device out. Your server doesn't allow a saved copy of your vault on devices, so nothing on this device can open your vault until you sign in again. Nothing on this device was removed, and logins andvari saved from other apps stay sealed until then."),

    /**
     * [LockedScreen.endLineBesideSignOut]: as [SIGNED_OUT_KEYS_AT_SERVER], said where a way out that signs this kept account
     * out stands beside it. Must not tell them to sign in again. No values.
     */
    SIGNED_OUT_KEYS_AT_SERVER_SIGN_OUT_FIRST("Your server doesn't allow a saved copy of your vault on devices, so nothing on this device can open that account until you sign in again. Nothing on this device was removed, and logins andvari saved from other apps stay sealed until then."),

    /** [VaultUnlockResult.KEYS_AT_SERVER_UNREACHABLE]: said in place after the unlock. No values. */
    UNLOCK_KEYS_AT_SERVER_UNREACHABLE("andvari couldn't reach your server, and under your server's rules only the server can check your master password. Nothing was opened, and nothing on this device was removed. Try again once the server can be reached."),

    /** [VaultUnlockResult.KEYS_AT_SERVER_ENDED]: said in place after the unlock, beside [LockedScreen.endLine]. No values. */
    UNLOCK_KEYS_AT_SERVER_ENDED("Nothing was opened, and nothing on this device was removed. Nothing opens here until you sign in again."),

    /**
     * [VaultUnlockResult.KEYS_AT_SERVER_REFUSED]: the server answered and refused to hand over the account's keys (not a
     * wait, not the session's end). Never "the server did not answer". No values.
     */
    UNLOCK_KEYS_AT_SERVER_REFUSED("andvari couldn't confirm your account's security details with this server, so it didn't open your vault, and your master password wasn't checked. Nothing on this device was removed. Ask the server's admin what changed."),

    /**
     * [KitScreen.idleWarningLine]: thirty seconds before the kit screen's idle limit locks the app, where the limit is longer
     * than thirty seconds (a shorter one has [KIT_IDLE_WARNING_SHORT]).
     */
    KIT_IDLE_WARNING("In 30 seconds andvari locks and hides this kit. Tap, click or press a key to keep it here."),

    /**
     * [KitScreen.idleWarningLine] where the limit is thirty seconds or less, so the warning shows from the start of the
     * screen. {0} the limit in whole seconds ([KitScreen.idleWarning] fills it).
     */
    KIT_IDLE_WARNING_SHORT("If nobody touches this screen for {0} seconds, andvari locks and hides this kit to keep it safe. Tap, click or press a key to keep it on screen."),
    KIT_IDLE_WARNING_SHORT_ONE("If nobody touches this screen for 1 second, andvari locks and takes this kit off the screen. Tap, click or press a key to keep it here."),

    /**
     * [KitWipedNotice.whyHere] and [KeptStops.lineWithoutKit]: why this device cannot open the account, once the kit shown
     * with the refusal is gone or typed back; none of them is about the kit. Another account is kept here.
     */
    KIT_NOT_HERE_WHY_ANOTHER_KEPT("This device still keeps another account. Sign out of it first: signing out says how many of its changes haven't synced."),

    /** As [KIT_NOT_HERE_WHY_ANOTHER_KEPT]: this device holds its server's operator account. */
    KIT_NOT_HERE_WHY_OPERATOR_HELD("This device holds the server's admin account, so it can't open this one until you remove that account from this device (signing out isn't enough)."),

    /** As [KIT_NOT_HERE_WHY_ANOTHER_KEPT]: the identity fault. */
    KIT_NOT_HERE_WHY_IDENTITY_FAULT("This device knows this address as another account, or with different security details, so it keeps nothing of this account. Sign in to it on another device."),

    /** As [KIT_NOT_HERE_WHY_ANOTHER_KEPT]: the server's keys are not the ones this device knows; the way out is the copy's removal. */
    KIT_NOT_HERE_WHY_SERVER_KEYS("This account's security details from the server don't match this device's copy: either the server is giving different ones, or this copy is damaged. To go on here, remove this device's copy (it says first how many changes made here weren't sent), then sign in again."),

    /** As [KIT_NOT_HERE_WHY_ANOTHER_KEPT]: this device's copy of the account is damaged; the way out is the copy's removal. */
    KIT_NOT_HERE_WHY_COPY_DAMAGED("This device's copy of the account is damaged, so andvari didn't open it. Remove this device's copy (it says first how many changes weren't sent, or that it can't tell), then sign in again."),

    /** As [KIT_NOT_HERE_WHY_ANOTHER_KEPT]: not opened here, for no reason this device can name. */
    KIT_NOT_HERE_WHY_NOT_OPENED("This device didn't open the account. Sign in to it again."),

    /**
     * [ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT]: a recovery the server made, then not opened here because this device keeps
     * another account. Never "nothing was changed" ([RECOVERY_ANOTHER_ACCOUNT_KEPT] is the stop before the commit).
     */
    RECOVERY_COMMITTED_ANOTHER_ACCOUNT_KEPT("Your new master password is set, and your old recovery kit no longer works. This device still keeps another account, so it didn't open this one. Sign out of it first (signing out says how many of its changes haven't synced), then sign in with the new password."),

    /**
     * [KitScreen.earlierKitVoidLine]: first on the reveal of a kit made because one shown on this device before was never
     * confirmed (a lock took it, or it was left).
     */
    KIT_EARLIER_NOT_CONFIRMED_VOID("An earlier recovery kit on this device was never confirmed and no longer works. Destroy any copy of it you wrote down, printed or saved, and save this one."),

    /**
     * [KitScreen.earlierKitVoidLine]: first on the reveal of the new kit made after three wrong entries on the check of
     * the one before, which the new kit voided at the server.
     */
    KIT_NEW_AFTER_THREE_WRONG("Those groups didn't match three times, so andvari made a new kit. The earlier one no longer works: destroy any copy of it, and save this one."),

    /** [KitScreen.resumedLine]: above the check of a kit made in Settings when that check comes back after an unlock. */
    KIT_CHECK_RESUMED("Finish checking your new recovery kit."),

    /** [KitScreen.resumedLine]: above the reveal of a kit made in Settings when that kit comes back after an unlock. */
    KIT_REVEAL_RESUMED("Finish saving your new recovery kit."),

    /**
     * On [KitStep.NOT_MADE] with [KitScreen.checkFailed]: three wrong entries on the check; the master password makes a
     * new kit, which replaces the one shown before. Not [KIT_NOT_MADE], which stays for a kit the server did not take.
     */
    KIT_THREE_WRONG_ENTER_PASSWORD("Those groups didn't match three times. Enter your master password to make a new kit: it replaces the one you just saw."),

    /** After a recovery's commit the server took, whose answer did not open the account here ([ReplacePasswordResult.COMMITTED_NOT_OPENED]). */
    RECOVERY_COMMITTED_NOT_OPENED("Your new master password is set, and your old recovery kit no longer works. The server's answer didn't open the account on this device, so this device keeps nothing of it and no new kit could be shown: sign in with the new master password, and andvari then shows you a new kit to save."),

    /**
     * Beside every kit shown with a refusal after a commit ([KitScreen.notKeptHoldsLine]): how long the kit holds. This
     * device cannot tell the server that the kit was typed back, so the next sign-in to the account, on any device, shows
     * a new kit that replaces this one.
     */
    KIT_NOT_KEPT_HOLDS_UNTIL_SIGN_IN("Keep this kit until you next sign in to this account. That sign-in, on any device, shows you a new kit, and this one stops working."),

    /** On the kit screen after a recovery or registration whose session this device refused for another reason, which the result says ([KitScreen.notKeptLine]). */
    KIT_NOT_KEPT_HERE("This is now this account's only recovery kit: any earlier kit no longer works. Save it now."),

    /**
     * On the reveal of a kit made in Settings whose answer was lost after its request left ([KitScreen.earlierKitVoidLine]):
     * the server may hold this new kit or still the old one, and this device cannot tell which.
     */
    KIT_ANSWER_LOST_KEEP_BOTH("andvari didn't get a clear answer from the server, so it can't tell whether this new kit is the one that works. Save it now, and keep your old kit too."),

    /** After a recovery's commit the server took, refused here as the identity fault ([ReplacePasswordResult.IDENTITY_FAULT_COMMITTED]); also the kit screen's line. */
    RECOVERY_COMMITTED_IDENTITY_FAULT("Your new master password is set, and your old recovery kit no longer works: save this kit now. This device knows this address as another account, or with different security details, so it didn't open the account and keeps nothing of it."),

    /** After a recovery's commit the server took, refused here because the session's key does not open this device's copy ([ReplacePasswordResult.SERVER_KEYS_NOT_KNOWN_HERE_COMMITTED]); also the kit screen's line. */
    RECOVERY_COMMITTED_SERVER_KEYS_NOT_KNOWN_HERE("Your new master password is set, and your old recovery kit no longer works: save this kit now. This account's security details from the server don't match this device's copy, so andvari didn't open the account here: either the server is giving different ones, or this copy is damaged. Remove this device's copy (it says first how many changes made here weren't sent), then sign in with the new password."),

    /** After a recovery's commit the server took, refused here for another reason of the keeper's ([ReplacePasswordResult.COMMITTED_NOT_KEPT]); also the kit screen's line. */
    RECOVERY_COMMITTED_NOT_KEPT("Your new master password is set, and your old recovery kit no longer works: save this kit now. This device didn't open the account: sign in with the new password."),

    /** After a recovery's commit the server took, refused here because this device holds its server's operator account ([ReplacePasswordResult.OPERATOR_ACCOUNT_HELD_COMMITTED]); also the kit screen's line. */
    RECOVERY_COMMITTED_OPERATOR_ACCOUNT_HELD("Your new master password is set, and your old recovery kit no longer works: save this kit now. This device holds the server's admin account, so it didn't open this account. Remove the admin account from this device first, then sign in with the new password."),

    /** After a recovery's commit the server took, refused here because this device's copy of the account is damaged ([ReplacePasswordResult.KEPT_COPY_DAMAGED_COMMITTED]); also the kit screen's line. */
    RECOVERY_COMMITTED_KEPT_COPY_DAMAGED("Your new master password is set, and your old recovery kit no longer works: save this kit now. This device's copy of the account is damaged, so andvari didn't open it. Remove this device's copy (it says first how many changes weren't sent, or that it can't tell), then sign in with the new password."),

    /** A flow stopped because this device holds its server's operator account (the keeper's own reason, `operator_account_held`), at every place that can show it. */
    OPERATOR_ACCOUNT_HELD_HERE("This device holds the server's admin account, so nothing was changed. Remove it from this device first (signing out isn't enough), then try again."),

    /** A flow stopped because this device's copy of the account is damaged (the keeper's own reason, `kept_copy_damaged`), at every place that can show it. */
    KEPT_COPY_DAMAGED("This device's copy of the account is damaged, so nothing was changed. Remove it from this device (removing it says first how many changes made here weren't sent, or that it can't tell), then sign in or recover the account."),

    /** [OperatorConsole.policyRefusal]: the server refused the policy, answering that its key cost is below the server's floor. */
    OPERATOR_POLICY_KDF_TOO_WEAK("The server refused these rules: it doesn't accept master-password hashing set this low. Nothing was stored. Raise the passes or the memory, then save again."),

    /** [OperatorConsole.policyRefusal]: the server refused the policy, answering that the memory cost is not a whole number of KiB. */
    OPERATOR_POLICY_KDF_MEM_NOT_KIB("The server refused these rules: it takes the master-password hashing's memory only as a multiple of 1024 bytes. Nothing was stored. Correct it, then save again."),

    /** [OperatorConsole.policyRefusal]: the server refused the policy, answering that one of its fields is outside its bounds. */
    OPERATOR_POLICY_OUT_OF_BOUNDS("The server refused these rules: it doesn't accept one of the values. Nothing was stored. Check the values, then save again."),

    /** [LinkDeviceEnd.TOO_MANY], on the new device: {0} the wait the server named ([AppApi.retryAfterSeconds]), where it named one. */
    DEVICE_LINK_TOO_MANY("The server refused this link's requests as too many for now, so the link stopped and nothing was linked. Wait {0}, then start again with a new link from your other device."),

    /** [DeviceLinkHost.Ended.line], on the device that showed the link: {0} the wait the server named, where it named one. */
    DEVICE_LINK_HOST_TOO_MANY("The server refused this link's requests as too many for now, so the link stopped and nothing was linked. Wait {0}, then show a new link."),

    /**
     * [EntryScreen.LinkDeviceEnded.lineNow], on the new device, once the wait the server named at a [LinkDeviceEnd.TOO_MANY]
     * end has run out ([NamedWait.over]). In place of [DEVICE_LINK_TOO_MANY]; never "the server named no wait".
     */
    DEVICE_LINK_TOO_MANY_WAIT_OVER("The server refused this link's requests as too many for now, so the link stopped and nothing was linked. The wait it asked for is over: start again with a new link from your other device."),

    /**
     * [DeviceLinkHost.Ended.lineNow], on the device that showed the link, once the wait the server named at a too-many end has
     * run out ([NamedWait.over]). In place of [DEVICE_LINK_HOST_TOO_MANY]; never "the server named no wait".
     */
    DEVICE_LINK_HOST_TOO_MANY_WAIT_OVER("The server refused this link's requests as too many for now, so the link stopped and nothing was linked. The wait it asked for is over: show a new link."),

    /**
     * [DeviceLinkHostEnd.PROOF_REFUSED], on the device that showed the link: the server refused the approval's proof of
     * the master password after that password opened this account here. Nothing was approved, and the link has ended.
     */
    DEVICE_LINK_PROOF_REFUSED("The server didn't accept your master password, so the new device wasn't added. To try again, choose Add a device. If this keeps happening, sign in again."),

    /** [LinkPasswordResult.CODE_REFUSED_LINK_STAYS]: the link's password screen is back at the password, and the link stays. */
    DEVICE_LINK_CODE_REFUSED_LINK_STAYS("That two-step code didn't work, and the link is still open. Enter your master password and the current code again."),

    /** A sign-in refused after the two-step code ([SignInAnswer.REFUSED_AFTER_CODE]). */
    SIGN_IN_REFUSED_AFTER_CODE("That two-step code didn't work. It was probably wrong or already used. Try again with a new code."),

    /**
     * For a sign-in screen that draws the move in place, in place of the wrong-password line, when the server said it
     * moved and a card this device verified from its pin names the new address. {0} the server's name, {1} the new
     * address. Its press would be the existing follow of the move ("Use the new address"). No screen draws it in 1.0:
     * [SignInAnswer.SERVER_MOVED] moves the person to the screen of that server, whose card says the move.
     */
    SIGN_IN_SERVER_MOVED("{0} has moved to {1}, and andvari checked that the move was signed by its operator. Your master password wasn't the problem. Choose Use the new address to sign in there."),

    /**
     * [SignInAnswer.SERVER_MOVED_UNCONFIRMED]: the server said it moved, and no card this device verified names a new
     * address. No press: nothing is followed on the server's word alone.
     */
    SIGN_IN_SERVER_MOVED_UNCONFIRMED("This server says it has moved to a new address, but andvari can't confirm the move yet, so it hasn't changed anything. Your master password wasn't the problem. Try again later, or ask the person who runs your server."),

    /** A device link that stopped after the two-step code ([LinkDeviceEnd.REFUSED_AFTER_CODE]). */
    DEVICE_LINK_REFUSED_AFTER_CODE("That two-step code didn't work, so nothing was linked. Start again with a new link from your other device."),

    /**
     * A device link stopped before its pickup for an address this device knows under another account, where it holds a
     * record of the link's account's key and the link alone cannot tell a remade account from a substitution
     * ([LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL]): true of both causes, it points to the sign-in, which tells them apart.
     */
    DEVICE_LINK_IDENTITY_CANNOT_TELL("andvari stopped this link, so nothing was linked. It couldn't confirm your account's security details with this server. Sign in on this device with your email and master password instead."),

    /** An operator's answer that names another account than the one this device keeps for the address ([EntryScreen.OperatorHelp.notTheKeptAccount]). */
    ASSIST_NOT_THE_KEPT_ACCOUNT("The admin's answer names a different account from the one this device keeps for this address, so nothing was changed and the request stays as it is. Tell the server's admin."),

    /**
     * Short only by the file sizes the items say they have, which another member may have
     * written: the copy goes on and the server decides. {0} the storage limit, {1} how much more the stated sizes need.
     */
    SPACE_SHORT_DECLARED("This may not all fit: by the sizes its files state, it needs {1} more than your account has left of its {0}. Those sizes may be wrong, so andvari goes on and tells you about anything the server refuses."),

    // ---- the vault content's own lines ([io.silencelen.andvari.core.app.content.ContentCopy]); a name goes in through
    // ContentCopy.fillNames, which quotes it once, by the sentence, and leaves the plain words for a missing name unquoted ----

    /** A held vault's line when its owner (not this account) deleted it. {0} until when this device keeps the copy ([HELD_KEPT_UNTIL]). */
    HELD_DELETED_BY_OWNER("Deleted by its owner. {0}"),

    /** A held vault's line when its owner (not this account) deleted it for good. {0} as above. */
    HELD_PURGED_BY_OWNER("Deleted for good by its owner. {0}"),

    /** A held vault's line when this account left it. {0} as above. */
    HELD_LEFT("You left. {0}"),

    /** A held vault's line when this account's access was removed. {0} as above. */
    HELD_ACCESS_REMOVED("Your access was removed. {0}"),

    /**
     * A held vault's line when this account left it by its own leave, signed for a decline, that reached the server after
     * the person accepted the same invitation, in place of [HELD_ACCESS_REMOVED] and
     * [HELD_LEFT]. {0} as above.
     */
    HELD_DECLINED_AFTER_ACCEPT("You declined this vault earlier, and that answer reached the server after you accepted. Ask the vault's owner to add you again. {0}"),

    /** The sentence a held vault's line ends with: {0} the day this device stops keeping its copy ("November 19"). */
    HELD_KEPT_UNTIL("Kept on this device until {0}."),

    /**
     * A held vault's whole line while this account was added to it again and this device holds an invitation it can
     * answer now, so its copy does not open (closed for that stretch, and true of a decline
     * too): it stands in the place of the reason and of
     * [HELD_KEPT_UNTIL] together. {0} the vault, {1} the day this device stops keeping its copy, as [HELD_KEPT_UNTIL]
     * gets it.
     */
    HELD_ADDED_AGAIN("You were added to “{0}” again. Until you answer, this device can't open the copy it kept. Accept before {1} to get it back, or decline to open the copy again. On that day it goes from this device."),

    /**
     * The sentence a held vault's line ends with, in place of [HELD_KEPT_UNTIL], while its copy holds changes not saved
     * elsewhere (parked with it, a change the server refused for good and this device kept among them): such a copy has
     * no end date.
     */
    HELD_KEPT_UNSAVED("This device keeps its copy while the copy holds changes that aren't saved anywhere else. It goes once they're saved elsewhere, or when you remove it."),

    /**
     * [HELD_ADDED_AGAIN] while the copy holds changes not saved elsewhere, so it has no end date:
     * {0} the vault.
     */
    HELD_ADDED_AGAIN_UNSAVED("You were added to “{0}” again. Until you answer, this device can't open the copy it kept. Accept to get it back, or decline to open the copy again. The copy holds changes that aren't saved anywhere else, so it stays on this device until they're saved elsewhere or you remove it."),

    /** {0} the vault. A notice: its owner deleted it, and its items left this device. */
    NOTICE_VAULT_DELETED("“{0}” was deleted by its owner. Its items were moved off this device."),

    /**
     * Follows [NOTICE_VAULT_DELETED] when edits made here had not reached the server: {0} how many. It names no period:
     * how long the server keeps a deleted vault restorable is the operator's setting (none to ten years), and this device
     * keeps its copy, with the edits, until the date the holding area shows.
     */
    NOTICE_EDITS_KEPT_MANY("{0} edits made on this device hadn't reached the server. andvari keeps them with this device's copy and sends them if the vault is restored while this device still has that copy."),

    /** {0} the vault. A notice: its owner deleted it for good. */
    NOTICE_VAULT_PURGED("“{0}” was deleted for good by its owner. A copy stays on this device for 30 days under Recently removed."),

    /** {0} the vault. A notice: this account's access to it was removed. */
    NOTICE_ACCESS_REMOVED("Your access to “{0}” was removed."),

    /** {0} the vault. A notice: this account left it. */
    NOTICE_LEFT("You left “{0}”."),

    /** {0} the vault. A notice: its deletion was undone. */
    NOTICE_RESTORED("“{0}” was restored."),

    /**
     * {0} the item, {1} the vault. A notice: a change this device sent brought back an item that had been deleted
     * elsewhere (by another device or another member); it is back with the change, and no copy was made.
     */
    NOTICE_ITEM_BROUGHT_BACK_ONE("Your change to “{0}” in “{1}” brought it back: it had been deleted elsewhere. It's back with your change, and no copy was made."),

    /** As [NOTICE_ITEM_BROUGHT_BACK_ONE], {0} changes in the vault {1} (or one whose item's name is not known). */
    NOTICE_ITEM_BROUGHT_BACK_MANY("{0} of your changes in “{1}” brought back items that had been deleted elsewhere. They're back with your changes, and no copies were made."),

    /**
     * {0} the item, {1} the vault. A notice: a delete this device sent was not applied, because the item had been
     * changed elsewhere first (by another device or another member); the item is back as it stands on the server.
     */
    NOTICE_ITEM_DELETE_REFUSED_ONE("“{0}” in “{1}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."),

    /** As [NOTICE_ITEM_DELETE_REFUSED_ONE], for one item whose name is not known: {0} the vault. */
    NOTICE_ITEM_DELETE_REFUSED_UNNAMED("An item in “{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."),

    /** As [NOTICE_ITEM_DELETE_REFUSED_ONE], {0} deletes in the vault {1}. */
    NOTICE_ITEM_DELETE_REFUSED_MANY("{0} items in “{1}” weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone."),

    /** As [NOTICE_ITEM_DELETE_REFUSED_ONE], in a vault with no name to show: {0} the item. */
    NOTICE_ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME("“{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."),

    /** As [NOTICE_ITEM_DELETE_REFUSED_UNNAMED], in a vault with no name to show. */
    NOTICE_ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME("An item wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."),

    /** As [NOTICE_ITEM_DELETE_REFUSED_MANY], in a vault with no name to show: {0} how many. */
    NOTICE_ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME("{0} items weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone."),

    // A conflict copy of an item with files waits on this device (ItemNotice.CONFLICT_COPY_WAITS). The line is an opening
    // chosen by the copy's road (the other change from a push answer, or a flagged row), then a closing chosen by where the
    // copy waits (kept at rest on this device, or held in memory only), joined by one space.

    /** The waiting notice's opening for a copy of the other change (push road),ONE: {0} the item, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_ONE("“{0}” in “{1}” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy."),

    /** The waiting notice's opening for a copy of the other change (push road),UNNAMED: {0} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_UNNAMED("An item in “{0}” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy."),

    /** The waiting notice's opening for a copy of the other change (push road),MANY: {0} how many, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_MANY("{0} items in “{1}” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies."),

    /** The waiting notice's opening for a copy of a flagged row,ONE: {0} the item, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_FLAGGED_ONE("“{0}” in “{1}” was changed in two places, so andvari is saving a copy of it."),

    /** The waiting notice's opening for a copy of a flagged row,UNNAMED: {0} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_FLAGGED_UNNAMED("An item in “{0}” was changed in two places, so andvari is saving a copy of it."),

    /** The waiting notice's opening for a copy of a flagged row,MANY: {0} how many, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_FLAGGED_MANY("{0} items in “{1}” were changed in two places, so andvari is saving copies of them."),

    /** The waiting notice's opening for a copy of the newer version this device held (held-newer road), one copy: {0} the item, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE("“{0}” in “{1}” now shows a change made on another device to an older version, so andvari is saving this device's newer version as a copy beside it."),

    /** The waiting notice's opening for a copy of the newer version this device held, item name unknown: {0} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_UNNAMED("An item in “{0}” now shows a change made on another device to an older version, so andvari is saving this device's newer version as a copy beside it."),

    /** The waiting notice's opening for copies of the newer versions this device held, several: {0} how many, {1} the vault. */
    NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_MANY("{0} items in “{1}” now show changes made on other devices to older versions, so andvari is saving this device's newer versions as copies beside them."),

    /** The waiting notice's closing for copies kept at rest on this device: the tail forone copy (ONE and UNNAMED). */
    NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE("The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent."),

    /** The waiting notice's closing for copies kept at rest on this device: the tail forseveral copies (MANY). */
    NOTICE_CONFLICT_COPY_WAITS_KEPT_MANY("The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent."),

    /** The waiting notice's closing for copies held in memory only: the tail forone copy (ONE and UNNAMED). */
    NOTICE_CONFLICT_COPY_WAITS_MEMORY_ONE("The server hasn't taken the copy yet: andvari is holding it on this device, and keeps trying to send it. Keep andvari open, unlocked and signed in until it's sent."),

    /** The waiting notice's closing for copies held in memory only: the tail forseveral copies (MANY). */
    NOTICE_CONFLICT_COPY_WAITS_MEMORY_MANY("The server hasn't taken them yet: andvari is holding them on this device, and keeps trying to send them. Keep andvari open, unlocked and signed in until they're sent."),

    // A conflict copy landed without some of its files (ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT), said once per copy. The
    // push road's lines as written; an item whose name is not known, and the flagged road, swap the part that names the
    // item (the _PREFIX keys below). {0} the item, {1} the file's name (ONE) or the count, {2} and {3} names in curly
    // quotes joined as “a”, “b” and “c”.

    /** Left out because the server no longer holds them,ONE, file name known. */
    NOTICE_CONFLICT_COPY_GONE_ONE("The copy of the change made elsewhere to “{0}” is saved, but its attached file “{1}” was left out: the server no longer holds it for you."),

    /** Left out because the server no longer holds them,ONE, no file name. */
    NOTICE_CONFLICT_COPY_GONE_ONE_UNNAMED("The copy of the change made elsewhere to “{0}” is saved, but 1 attached file was left out: the server no longer holds it for you."),

    /** Left out because the server no longer holds them,MANY, every file name known. */
    NOTICE_CONFLICT_COPY_GONE_MANY("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out because the server no longer holds them for you: {2}."),

    /** Left out because the server no longer holds them,MANY, not every name known. */
    NOTICE_CONFLICT_COPY_GONE_MANY_UNNAMED("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: the server no longer holds them for you."),

    /** Left out because they would not open,ONE, file name known. */
    NOTICE_CONFLICT_COPY_UNOPENED_ONE("The copy of the change made elsewhere to “{0}” is saved, but its attached file “{1}” was left out: andvari couldn't open it."),

    /** Left out because they would not open,ONE, no file name. */
    NOTICE_CONFLICT_COPY_UNOPENED_ONE_UNNAMED("The copy of the change made elsewhere to “{0}” is saved, but 1 attached file was left out: andvari couldn't open it."),

    /** Left out because they would not open,MANY, every name known. */
    NOTICE_CONFLICT_COPY_UNOPENED_MANY("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out because andvari couldn't open them: {2}."),

    /** Left out because they would not open,MANY, not every name known. */
    NOTICE_CONFLICT_COPY_UNOPENED_MANY_UNNAMED("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: andvari couldn't open them."),

    /** Left out for both reasons,every file name known: {2} the names the server no longer holds, {3} those that would not open. */
    NOTICE_CONFLICT_COPY_JOINED("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out. The server no longer holds {2} for you, and andvari couldn't open {3}."),

    /** Left out for both reasons,not every name known. */
    NOTICE_CONFLICT_COPY_JOINED_UNNAMED("The copy of the change made elsewhere to “{0}” is saved, but {1} attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest."),

    /** The left-out notice: the part of each push-road form that names the item. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX("The copy of the change made elsewhere to “{0}” is saved, but"),

    /** The left-out notice, item name unknown: in place of [NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX]. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_UNKNOWN("A copy of a change made elsewhere is saved, but"),

    /** The left-out notice on the flagged road: in place of [NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX]. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_FLAGGED("The copy andvari made of “{0}” is saved, but"),

    /** The left-out notice on the flagged road, item name unknown. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_FLAGGED_UNKNOWN("A copy andvari made of an item is saved, but"),

    /** The left-out notice on the held-newer road: in place of [NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX]. {0} the item. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER("“{0}” now shows a change made on another device to an older version. This device's newer version is saved as a copy beside it, but"),

    /** The left-out notice on the held-newer road, item name unknown. */
    NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER_UNKNOWN("An item now shows a change made on another device to an older version. This device's newer version is saved as a copy beside it, but"),

    // A waiting copy was given up (ItemNotice.CONFLICT_COPY_GIVEN_UP), said once per copy, by road.

    /** The given-up notice on the push road,READER-ONLY, or the held copy can't be read, ONE: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_ONE("andvari couldn't save the copy of the change made elsewhere to “{0}”. That change is still in the item's history in the web vault and the andvari apps."),

    /** The given-up notice on the push road,READER-ONLY/UNREADABLE, MANY: {0} how many. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_MANY("andvari couldn't save the copies of {0} changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps."),

    /** The given-up notice on the push road,VAULT GONE, ONE: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_GONE_ONE("andvari couldn't save the copy of the change made elsewhere to “{0}”: you no longer have access to the vault it was in."),

    /** The given-up notice on the push road,VAULT GONE, MANY: {0} how many. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_GONE_MANY("andvari couldn't save the copies of {0} changes made elsewhere: you no longer have access to the vault they were in."),

    /** The given-up notice on the push road:the part of the ONE forms that names the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_NAMED("the copy of the change made elsewhere to “{0}”"),

    /** The given-up notice on the push road,ITEM NAME UNKNOWN: in place of [NOTICE_CONFLICT_COPY_GIVEN_UP_NAMED]. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_NAMED_UNKNOWN("a copy of a change made elsewhere"),

    /** The given-up notice on the push road:the reader form's pointer. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_POINTER("That change is still in the item's history in the web vault and the andvari apps."),

    /** The given-up notice on the push road,ITEM NAME UNKNOWN: in place of [NOTICE_CONFLICT_COPY_GIVEN_UP_POINTER]. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_POINTER_UNKNOWN("That change is still in its item's history in the web vault and the andvari apps."),

    /** The given-up notice on the flagged road,READER-ONLY or unreadable, ONE: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_ONE("andvari couldn't save a copy of “{0}”. Nothing is lost: the copy would only have repeated a version of “{0}” you can still see in the web vault and the andvari apps."),

    /** The given-up notice on the flagged road,READER-ONLY or unreadable, MANY: {0} how many. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_MANY("andvari couldn't save copies of {0} items. Nothing is lost: each copy would only have repeated a version of its item you can still see in the web vault and the andvari apps."),

    /** The given-up notice on the flagged road,READER-ONLY or unreadable, ITEM NAME UNKNOWN. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_UNKNOWN("andvari couldn't save a copy of an item. Nothing is lost: the copy would only have repeated a version of that item you can still see in the web vault and the andvari apps."),

    /** The given-up notice on the flagged road,VAULT GONE, ONE: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_ONE("andvari couldn't save a copy of “{0}”: you no longer have access to the vault it was in."),

    /** The given-up notice on the flagged road, VAULT GONE, item name unknown. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN("andvari couldn't save a copy of an item: you no longer have access to the vault it was in."),

    /** The given-up notice for a kept copy whose record no longer opens on this device: no road, vault or item known. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_UNOPENED("andvari couldn't save a copy of an item: the copy kept on this device could no longer be opened."),

    /** The second line under the waiting notice while the copy's last refusal is quota_exceeded: the personal vault, or one this account owns. */
    NOTICE_CONFLICT_COPY_WAITS_FULL_YOURS("The copy is waiting because you're out of space on this server. To make room, delete items you no longer need and then delete them forever from the trash, or ask the operator for more space."),

    /** The second line under the waiting notice while the copy's last refusal is quota_exceeded: a vault someone else owns. */
    NOTICE_CONFLICT_COPY_WAITS_FULL_THEIRS("The copy is waiting because the vault's owner is out of space on this server: ask them to free up space."),

    /** The given-up notice on the flagged road,VAULT GONE, MANY: {0} how many. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_FLAGGED_GONE_MANY("andvari couldn't save copies of {0} items: you no longer have access to the vault they were in."),

    // A kept value's or a moved copy's own save went over a change made elsewhere (ItemNotice.CONFLICT_COPY_SAVED_OVER),
    // said once per vault.

    /** The saved-over notice, ONE: {0} the item as saved, its mark included, {1} the vault. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_ONE("andvari saved “{0}” in “{1}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),

    /** The saved-over notice, ONE, the vault has no name to show: {0} the item as saved. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_ONE_NO_VAULT("andvari saved “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),

    /** The saved-over notice, ONE, the item's name not known: {0} the vault. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_UNNAMED("andvari saved an item in “{0}” over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),

    /** The saved-over notice, ONE, neither name known. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_UNNAMED_NO_VAULT("andvari saved an item over a change made elsewhere. That change is still in the item's history in the web vault and the andvari apps."),

    /** The saved-over notice, MANY: {0} how many, {1} the vault. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_MANY("andvari saved {0} items in “{1}” over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps."),

    /** The saved-over notice, MANY, the vault has no name to show: {0} how many. */
    NOTICE_CONFLICT_COPY_SAVED_OVER_MANY_NO_VAULT("andvari saved {0} items over changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps."),

    /** The given-up notice on the held-newer road, one per copy, for every give-up but a vault that is gone: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER("andvari couldn't save this device's newer version of “{0}” as a copy, and that version was removed from this device. It may still be in the item's history in the web vault and the andvari apps."),

    /** As [NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER], item name unknown (also a record that no longer opens). */
    NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN("andvari couldn't save this device's newer version of an item as a copy, and that version was removed from this device. It may still be in its item's history in the web vault and the andvari apps."),

    /** The given-up notice on the held-newer road, vault gone: {0} the item. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE("andvari couldn't save this device's newer version of “{0}” as a copy: you no longer have access to the vault it was in. That version was removed from this device."),

    /** The given-up notice on the held-newer road, vault gone, item name unknown. */
    NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE_UNKNOWN("andvari couldn't save this device's newer version of an item as a copy: you no longer have access to the vault it was in. That version was removed from this device."),

    /** {0} the vault. A warning: the server stopped serving it with no verified reason (spec 02 §10.6). */
    NOTICE_WITHHELD("The server stopped showing you “{0}”, and the vault gives no reason, so andvari keeps this device's copy, read-only. If nobody you share it with did this, the server may be misbehaving: ask the server's admin."),

    /** {0} the vault. A recovered edit (one only) could not be applied after the vault came back. */
    NOTICE_REPLAY_DENIED_ONE("A recovered edit to “{0}” couldn't be applied — your access may have changed while the vault was deleted."),

    /** {0} how many, {1} the vault: recovered edits that could not be applied after the vault came back. */
    NOTICE_REPLAY_DENIED_MANY("{0} recovered edits to “{1}” couldn't be applied — your access may have changed while the vault was deleted."),

    /** {0} the vault: as [NOTICE_REPLAY_DENIED_ONE], for a vault that was not deleted (taken away with no verified reason, or open again after a removal or a departure). */
    NOTICE_REPLAY_DENIED_BACK_ONE("The server didn't accept your edit to “{0}”, which waited on this device while the vault wasn't open to you. Your access may have changed."),

    /** {0} the count, {1} the vault: as [NOTICE_REPLAY_DENIED_BACK_ONE], for several edits. */
    NOTICE_REPLAY_DENIED_BACK_MANY("The server didn't accept {0} edits to “{1}”, which waited on this device while the vault wasn't open to you. Your access may have changed."),

    /** {0} the vault. One offline change refused because an attachment it named is gone. */
    NOTICE_WRITE_REJECTED_ATTACHMENT_ONE("An offline change to “{0}” couldn't be applied — an attachment it referenced no longer exists there."),

    /** {0} how many, {1} the vault: offline changes refused because attachments they named are gone. */
    NOTICE_WRITE_REJECTED_ATTACHMENT_MANY("{0} offline changes to “{1}” couldn't be applied — attachments they referenced no longer exist there."),

    /** {0} the vault. One offline change refused as too large. */
    NOTICE_WRITE_REJECTED_TOO_LARGE_ONE("An offline change to “{0}” couldn't be applied — it was too large for the server to accept."),

    /** {0} how many, {1} the vault: offline changes refused as too large. */
    NOTICE_WRITE_REJECTED_TOO_LARGE_MANY("{0} offline changes to “{1}” couldn't be applied — they were too large for the server to accept."),

    /**
     * {0} the item, {1} the vault. A warning notice: the server refused for good a change of this device to one item (the
     * account may no longer be allowed to change that vault). The item shows the server's version again; the person's
     * changed version is kept on this device, out of sight, and counted at sign-out and forget. Shown at the
     * moment it happens: beside a save of another item that the server stored, and at a sync.
     */
    NOTICE_WRITE_DENIED_ONE("The server didn't accept your change to “{0}” in “{1}”, so it isn't sent. This device shows what the server has, and what you wrote is kept on this device, out of sight. Your access to that vault may have changed."),

    /** As [NOTICE_WRITE_DENIED_ONE], {0} how many items' changes in the vault {1} were refused; each changed version is kept on this device. */
    NOTICE_WRITE_DENIED_MANY("The server didn't accept your changes to {0} items in “{1}”, so they aren't sent. This device shows what the server has, and what you wrote is kept on this device, out of sight. Your access to that vault may have changed."),

    /** {0} the vault. One offline change the server refused for another reason. */
    NOTICE_WRITE_REJECTED_ONE("An offline change to “{0}” couldn't be applied — the server refused it."),

    /** {0} how many, {1} the vault: offline changes the server refused for another reason. */
    NOTICE_WRITE_REJECTED_MANY("{0} offline changes to “{1}” couldn't be applied — the server refused them."),

    /** {0} the vault. A warning for a notice of a kind this app does not know. */
    NOTICE_SOMETHING_CHANGED("Something changed in “{0}”."),

    /** {0} the vault the item went to. */
    ITEM_MOVED_TO("Moved to “{0}”."),

    /** {0} the vault the copy went to. */
    ITEM_COPIED_TO("Copied to “{0}”."),

    /** {0} the item, {1} the vault: an earlier try's copy is there, unchanged since. */
    ITEM_ALREADY_COPIED("An earlier try already copied “{0}” to “{1}”, so nothing more was done. Delete the copy you don't need, or Cancel to start over."),

    /** {0} the item, {1} the vault: an earlier try's copy is there, and it changed since. */
    ITEM_ALREADY_COPIED_CHANGED("An earlier try already copied “{0}” to “{1}”, and it has changed since, so nothing more was done. Cancel to start over, or delete the copy you don't need."),

    /** {0} the item, {1} the vault it was copied into, {2} the vault it stayed in: a move whose original could not be deleted. */
    ITEM_IN_BOTH_VAULTS("“{0}” is now in both “{1}” and “{2}”: the copy was made, but the original couldn't be deleted."),

    /** {0} the item, {1} why its save with files failed (a sentence). */
    KEPT_SAVE_WITHOUT_FILES("“{0}” could not be saved with its files: {1}"),

    /** {0} the item: a save with files that was cut short is tried again at the next unlock. */
    KEPT_SAVE_LATER("“{0}” has not been saved with its files yet. andvari tries again the next time you unlock."),

    /** {0} the item: changed after its save with files was cut short; only the files it added were kept. */
    KEPT_SAVE_FILES_ONLY("“{0}” was changed after a save with files was cut short: the files it added were added to it as it is now, and nothing else of that save was kept."),

    /** {0} the item: as [KEPT_SAVE_FILES_ONLY], and the files that save took off are still in the item. */
    KEPT_SAVE_FILES_ONLY_REMOVALS_KEPT("“{0}” was changed after a save with files was cut short: the files it added were added to it as it is now, and nothing else of that save was kept: the files it took off are still in the item."),

    /** {0} the item: a save with files that was cut short could not be finished because the server ended the session; it is tried again after the next sign-in. */
    KEPT_SAVE_LATER_SIGN_IN("“{0}” hasn't been saved with its files yet. andvari will try again after you sign in."),

    /** {0} the new item, {1} why (a sentence), {2} the files ([COUNT_FILES_ONE] or many): a kept save of a new item let go for good. */
    KEPT_SAVE_GIVEN_UP_NEW("The new item “{0}” and the {2} added to it couldn't be saved. {1} Add them again if you still need them."),

    /** {0} the item, {1} why (a sentence), {2} the files ([COUNT_FILES_ONE] or many): a kept save of an edit let go for good. */
    KEPT_SAVE_GIVEN_UP_EDIT("Your changes to “{0}” and the {2} added with them couldn't be saved. {1} Make them again if you still need them."),

    /** Why a kept save is let go: a file set aside for it is no longer on this device (a sentence that fills {1} above). */
    KEPT_FILE_NOT_ON_DEVICE("A file set aside for this save is no longer on this device."),

    // ---- the vault's content, continued: what a lock cut short, copies out and in, and saved exports ----

    /** {0} the item whose save a lock overtook before this device kept it. */
    UNSAVED_AT_LOCK_ONE("Your change to “{0}” wasn't saved: andvari locked first. Make it again."),

    /** {0} and {1} the two items whose saves a lock overtook. */
    UNSAVED_AT_LOCK_TWO("Your changes to “{0}” and “{1}” weren't saved: andvari locked first. Make them again."),

    /** {0}, {1} and {2} the three items whose saves a lock overtook. */
    UNSAVED_AT_LOCK_THREE("Your changes to “{0}”, “{1}” and “{2}” weren't saved: andvari locked first. Make them again."),

    /** {0}, {1} and {2} three of the items whose saves a lock overtook, {3} how many more. */
    UNSAVED_AT_LOCK_MORE("Your changes to “{0}”, “{1}”, “{2}” and {3} more weren't saved: andvari locked first. Make them again."),

    /**
     * An import a lock stopped: one item saved, one not. One can be all it saved: a batch the server refuses as too large
     * is split, so single items land on their own.
     */
    LOCK_CUT_IMPORT_KEPT_ONE_LOST_ONE("The import stopped when andvari locked: 1 item was saved and 1 wasn't. Import the file again for the rest."),

    /** An import a lock stopped: one item saved, {0} not. */
    LOCK_CUT_IMPORT_KEPT_ONE_LOST_MANY("The import stopped when andvari locked: 1 item was saved and {0} weren't. Import the file again for the rest."),

    /** An import a lock stopped: {0} items saved (none included), one not. */
    LOCK_CUT_IMPORT_KEPT_MANY_LOST_ONE("The import stopped when andvari locked: {0} items were saved and 1 wasn't. Import the file again for the rest."),

    /** An import a lock stopped: {0} items saved (none included), {1} not. */
    LOCK_CUT_IMPORT_KEPT_MANY_LOST_MANY("The import stopped when andvari locked: {0} items were saved and {1} weren't. Import the file again for the rest."),

    /** [LOCK_CUT_COPY] when one item was copied: {0} the vault copied from, {1} the vault copied into, {2} how many it holds. */
    LOCK_CUT_COPY_ONE("The vault locked while andvari was copying the items of “{0}” into “{1}”. At least 1 of {2} was copied, and maybe a few more. Copy them again for the rest: andvari copies only what isn't there yet. Where an item changed after it was copied, the newer version may end up beside the older one."),

    /**
     * A copy of a vault's items into the personal vault that a lock cut short: {0} the vault copied from, {1} the personal
     * vault, {2} items copied at least, {3} items in all. Copying again copies every item again, also those already
     * copied: the line must say so, and never that a second copy makes no duplicates.
     */
    LOCK_CUT_COPY_TO_PERSONAL("andvari locked while copying the items of “{0}” into “{1}”. At least {2} of {3} were copied, and maybe a few more. Check “{1}” before you copy again: copying again copies every item, the ones already copied too."),

    /** [LOCK_CUT_COPY_TO_PERSONAL] when one item was copied: {0} the vault copied from, {1} the personal vault, {2} how many it holds. */
    LOCK_CUT_COPY_TO_PERSONAL_ONE("andvari locked while copying the items of “{0}” into “{1}”. At least 1 of {2} was copied, and maybe a few more. Check “{1}” before you copy again: copying again copies every item, the ones already copied too."),

    /** [NOTICE_EDITS_KEPT_MANY] for one edit. */
    NOTICE_EDITS_KEPT_ONE("1 edit made on this device hadn't reached the server. andvari keeps it with this device's copy and sends it if the vault is restored while this device still has that copy."),

    /** [SPACE_SHORT_ITEMS] when the work would go one item over: {0} the limit of items. */
    SPACE_SHORT_ITEMS_ONE_OVER("This didn't start: it would go 1 item over your account's limit of {0} items on this server. Delete items you no longer need, or ask the operator to raise the limit."),

    /** [SPACE_SHORT_ITEMS_ONE_OVER] where the account's limit of items is 1, so the limit is said in its one-form. */
    SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE("This didn't start: it would go 1 item over your account's limit of 1 item on this server. Delete items you no longer need, or ask the operator to raise the limit."),

    /** [SPACE_SHORT_ITEMS] where the account's limit of items is 1 and the work would go two or more over: {1} how many over. */
    SPACE_SHORT_ITEMS_LIMIT_ONE("This didn't start: it would go {1} items over your account's limit of 1 item on this server. Delete items you no longer need, or ask the operator to raise the limit."),

    /** [SPACE_SHORT_VAULTS] when the server allows one shared vault and the account owns it. */
    SPACE_SHORT_VAULTS_ONE("This didn't start: your account already owns 1 shared vault, the most this server allows, so a new one can't be made. Delete it if you no longer need it, or ask the operator to raise the limit. A vault you delete still counts until it can no longer be restored."),

    /** Under an item's history when it has no earlier versions (not the empty vault's line). */
    ITEM_HISTORY_EMPTY("This item has no earlier versions."),

    /** A save (or a deletion) the server refused for now because it ended the session: kept on this device, sent at the next sign-in. */
    SAVE_KEPT_SESSION_ENDED("Saved on this device. The server ended this session, so the change is sent when you sign in again."),

    /** A save (or a deletion) the server refused for now with too many requests: kept on this device, sent later by itself. */
    SAVE_KEPT_TOO_MANY("Saved on this device. The server asked andvari to wait, so the change is sent later by itself."),

    /** A save (or a deletion) the server refused for now with a fault of its own: kept on this device, sent when it answers again. */
    SAVE_KEPT_SERVER_FAULT("Saved on this device. The server had a problem, so the change is sent when it answers again."),

    /**
     * A save (or a deletion) over an item changed in two places, kept on this device because the server refused (403) to
     * let this device read the item's earlier versions it is sealed above: tried again by itself at later syncs.
     */
    SAVE_KEPT_VERSIONS_REFUSED("Saved on this device. The change isn't sent yet: the server didn't let andvari read this item's earlier versions first. andvari tries again later by itself."),

    /** A save (or a deletion) kept on this device because the vault refused to seal it again: tried again by itself at later syncs. */
    SAVE_KEPT_RESEAL_REFUSED("Saved on this device. The change isn't sent yet, and andvari tries again later by itself."),

    /** An import cut short on a copy kept only in memory: one item saved, one not, and that one is not sent later. */
    IMPORT_STOPPED_SAVED_ONE_NOT_ONE("The import stopped before it finished: 1 item was saved and 1 wasn't. andvari won't send that one by itself."),

    /** As [IMPORT_STOPPED_SAVED_ONE_NOT_ONE]: one item saved, {0} not. */
    IMPORT_STOPPED_SAVED_ONE_NOT_MANY("The import stopped before it finished: 1 item was saved and {0} weren't. andvari won't send those by itself."),

    /** As [IMPORT_STOPPED_SAVED_ONE_NOT_ONE]: {0} items saved (at least two), one not. */
    IMPORT_STOPPED_SAVED_MANY_NOT_ONE("The import stopped before it finished: {0} items were saved and 1 wasn't. andvari won't send that one by itself."),

    /** As [IMPORT_STOPPED_SAVED_ONE_NOT_ONE]: {0} items saved (at least two), {1} not. */
    IMPORT_STOPPED_SAVED_MANY_NOT_MANY("The import stopped before it finished: {0} items were saved and {1} weren't. andvari won't send those by itself."),

    /** Follows an IMPORT_STOPPED_ line when the import can be tried again: Retry imports what was not saved, without duplicates. */
    IMPORT_RETRY_THE_REST("Press Try again for the rest: that makes no duplicates."),

    /** An import cut short on a copy kept at rest (no answer, too many requests, a server fault): one item kept here, sent later. */
    IMPORT_KEPT_ONE("1 imported item is kept on this device and sent when the server answers again."),

    /** As [IMPORT_KEPT_ONE]: {0} items kept here, sent later. */
    IMPORT_KEPT_MANY("{0} imported items are kept on this device and sent when the server answers again."),

    /**
     * An import that is done whose items the list shows only after the next sync (the server took them all, and its last
     * answer did not come): {0} how many were added, {1} the vault. The line must say that they show after the next sync,
     * that importing the file again before then adds them twice, and (as the done line does) to delete the CSV file.
     */
    IMPORT_DONE_LISTED_LATER("Added {0} items to “{1}”. They show after the next sync, so don't import the file again before then. Then delete the CSV file: it holds your passwords in plain text."),

    /** [IMPORT_DONE_LISTED_LATER] for one item: {0} the vault. */
    IMPORT_DONE_LISTED_LATER_ONE("Added 1 item to “{0}”. It shows after the next sync, so don't import the file again before then. Then delete the CSV file: it holds your passwords in plain text."),

    /**
     * [IMPORT_DONE_LISTED_LATER] for an import the server took only part of: {0} how many it took (2 or more), {1} the
     * vault. The line of the rows it didn't accept follows, with the advice to delete the file.
     */
    IMPORT_DONE_LISTED_LATER_SOME_REFUSED("Added {0} items to “{1}”. They show after the next sync, so don't import the file again before then."),

    /** [IMPORT_DONE_LISTED_LATER_SOME_REFUSED] for one item taken: {0} the vault. */
    IMPORT_DONE_LISTED_LATER_SOME_REFUSED_ONE("Added 1 item to “{0}”. It shows after the next sync, so don't import the file again before then."),

    /** An import cut short on a copy kept at rest because the server ended the session: one item kept here, sent at the next sign-in. */
    IMPORT_KEPT_UNTIL_SIGN_IN_ONE("1 imported item is kept on this device. The server ended this session, so it's sent when you sign in again."),

    /** As [IMPORT_KEPT_UNTIL_SIGN_IN_ONE]: {0} items kept here, sent at the next sign-in. */
    IMPORT_KEPT_UNTIL_SIGN_IN_MANY("{0} imported items are kept on this device. The server ended this session, so they're sent when you sign in again."),

    /** One item copied out of a shared vault into the personal vault. */
    COPIED_TO_PERSONAL_ONE("Copied 1 item to your personal vault. Deleting the shared vault won't remove those copies."),

    /** {0} items copied out of a shared vault into the personal vault. */
    COPIED_TO_PERSONAL_MANY("Copied {0} items to your personal vault. Deleting the shared vault won't remove those copies."),

    /** One item of a held vault copied into the personal vault; [FILES_NOT_HANDED_OVER_ONE] or its many may follow. */
    COPIED_OUT_OF_HELD_ONE("Copied 1 item to your personal vault."),

    /** {0} items of a held vault copied into the personal vault. */
    COPIED_OUT_OF_HELD_MANY("Copied {0} items to your personal vault."),

    /** {0} the vault: one held item brought into it, with files left out (said by what follows). */
    BROUGHT_INTO_ONE("Copied 1 item to “{0}”."),

    /** {0} how many, {1} the vault: held items brought into it, with files left out. */
    BROUGHT_INTO_MANY("Copied {0} items to “{1}”."),

    /** Follows a copy out or in: one attached file the server no longer hands over was left out. */
    FILES_NOT_HANDED_OVER_ONE("1 attached file wasn't copied: the server no longer sends it to this device."),

    /** Follows a copy out or in: {0} attached files the server no longer hands over were left out. */
    FILES_NOT_HANDED_OVER_MANY("{0} attached files weren't copied: the server no longer sends them to this device."),

    /** {0} the file, {1} the folder, {2} what it holds ([EXPORT_CSV_HOLDS_ONE], [EXPORT_BACKUP_HOLDS], …): an export saved. */
    EXPORT_SAVED_TO("Saved “{0}” to {1}: {2}"),

    /** {0} the file, {1} what it holds: an export saved where the picker names no folder (Android's document picker). */
    EXPORT_SAVED("Saved “{0}”: {1}"),

    /** What a saved CSV export holds: one login, and the warning. */
    EXPORT_CSV_HOLDS_ONE("1 login. It holds every password in plain text: delete it once the other manager has imported it."),

    /** What a saved CSV export holds: {0} logins, and the warning. */
    EXPORT_CSV_HOLDS_MANY("{0} logins. It holds every password in plain text: delete it once the other manager has imported it."),

    /** What a saved backup holds: {0} the items ([COUNT_ITEMS_ONE] or many), {1} the vaults ([COUNT_VAULTS_ONE] or many). */
    EXPORT_BACKUP_HOLDS("{0} from {1}."),

    /** As [EXPORT_BACKUP_HOLDS], with {2} the files ([COUNT_FILES_ONE] or many). */
    EXPORT_BACKUP_HOLDS_FILES("{0} from {1}, with {2}."),

    /**
     * Follows a saved backup's holds line, before the line on files left out: {0} items of the chosen vaults (2 or more)
     * that this device can't open (a newer item format, a vault whose key doesn't open here), which the file only lists.
     */
    EXPORT_BACKUP_UNOPENED("Not in the backup: {0} items that this device can't open."),

    /** [EXPORT_BACKUP_UNOPENED] for exactly 1 item. */
    EXPORT_BACKUP_UNOPENED_ONE("Not in the backup: 1 item that this device can't open."),

    /** One item, in a count. */
    COUNT_ITEMS_ONE("1 item"),

    // ---- §3.7: a change to a shared vault that waits to be sent ([WaitingChange], [WaitingResult], [WaitingNotice]) ----

    /** [WaitingChange.line] for a vault's deletion that waits. No values. */
    WAITING_DELETE("andvari couldn't confirm that this vault was deleted."),

    /** [WaitingChange.line]: the server said it took the change, and this device has not read it back yet. No values. */
    WAITING_SERVER_SAYS_STORED("The server says it has this change, but it doesn't show here yet. andvari will keep trying, and makes no other change to this vault from this device until it does."),

    /** [WaitingChange.line]: known not made yet (the server asked this device to slow down). No values. */
    WAITING_NOT_MADE_YET("Waiting to sync. This change hasn't reached the server yet."),

    /** [WaitingChange.line]: its outcome cannot be told yet. No values. */
    WAITING_MAY_BE_MADE("Waiting to sync. The server hasn't confirmed this change yet, so it may already be made. andvari will keep trying."),

    /** [WaitingChange.sendingLine]. No values. */
    WAITING_SENDING("Syncing…"),

    /** [WaitingChange.withdrawLabel]: the button for a member's change. */
    WAITING_WITHDRAW("Withdraw"),

    /** [WaitingChange.withdrawLabel] for a deletion, and the question's second button: the deletion is withdrawn. */
    WAITING_KEEP_VAULT("Keep the vault"),

    /** The question's first button ([WaitingChanges.deleteWaitingNow]). */
    WAITING_DELETE_NOW("Delete it now"),

    /**
     * The question for a deletion that waits ([WaitingChange.asksForWord]), asked only after a look in the vault's log
     * that sent nothing. {0} the vault's name, or [WAITING_UNNAMED_VAULT].
     */
    WAITING_DELETE_ASK("Delete {0} now, or keep it? Deleting it removes the vault for everyone in it, with anything saved in it since. Keeping it withdraws the deletion."),

    /** [WaitingResult.WITHDRAWN_NOT_MADE]. No values. */
    WAITING_WITHDRAWN_NOT_MADE("Withdrawn. It won't be sent."),

    /** [WaitingResult.WITHDRAWN_MAY_BE_MADE]. No values. */
    WAITING_WITHDRAWN_MAY_BE_MADE("Withdrawn. andvari won't send it again, but it may already have reached the server: andvari checks the vault and tells you."),

    /** [WaitingResult.KEPT_NOT_DELETED]. No values. */
    WAITING_KEPT_NOT_DELETED("You kept the vault. The deletion is withdrawn, and it won't be made."),

    /** [WaitingResult.KEPT_MAY_BE_DELETED]. No values. */
    WAITING_KEPT_MAY_BE_DELETED("Withdrawn. andvari won't send the deletion again, but the server may already have it: andvari checks the vault and tells you."),

    /** [WaitingResult.DELETED]. No values. */
    WAITING_DELETED("The vault is deleted. Its owner can restore it for a while."),

    /** [WaitingResult.DELETE_STILL_WAITING]. No values. */
    WAITING_DELETE_STILL_WAITING("andvari couldn't confirm the deletion this time, so it still waits. The vault's row says where it stands."),

    /** [WaitingResult.DELETE_DID_NOT_HAPPEN]. No values. */
    WAITING_DELETE_DID_NOT_HAPPEN("Your deletion of this vault couldn't be saved: another change came first. Delete it again if you still want to."),

    /** [WaitingResult.DELETE_REFUSED]. No values. */
    WAITING_DELETE_REFUSED("The server didn't accept the deletion, so the vault wasn't deleted."),

    /** [WaitingResult.DELETE_GIVEN_UP]. No values. */
    WAITING_DELETE_GIVEN_UP("Your deletion couldn't be sent: a day went by since you deleted the vault. If you still want it deleted, delete it again."),

    /** [WaitingResult.STILL_SENDING]. No values. */
    WAITING_STILL_SENDING("This change is still being sent. Try again once that has finished."),

    /** [WaitingResult.SERVER_SAYS_STORED]. No values. */
    WAITING_SERVER_HAS_IT("The server says it already has this change, so it can't be withdrawn. To undo it, change it back once it shows."),

    /** [WaitingResult.NOTHING_WAITING]. No values. */
    WAITING_NOTHING_WAITS("Nothing waits for this vault anymore. What became of the change shows in the vault, or in a notice of its own."),

    /** [WaitingResult.NOT_OFFERED]. No values. */
    WAITING_NOT_OFFERED("This change can't be withdrawn or sent from here. Nothing was done."),

    /** [WaitingResult.RECORD_UNREADABLE]. No values. */
    WAITING_RECORD_UNREADABLE("andvari can't read what this device kept about the change right now. Nothing was done."),

    /**
     * [WaitingResult.FROZEN]: a vault frozen at the read that shows its server contradicting itself takes no act. Says
     * nothing of whether a change sent before the freeze was made. No values.
     */
    WAITING_VAULT_FROZEN("andvari found a problem with this vault, so it has stopped changing it on this device for good and sends nothing more for it."),

    /** The words for {0} of a notice where this device cannot name the vault; never quoted, never another flow's words. */
    WAITING_UNNAMED_VAULT("a shared vault whose name this device can't read"),

    /** [WaitingNotice.line]: the person's own deletion, which waited for their word, is in the vault's log. {0} the vault. */
    WAITING_FOUND_DELETED("Your earlier deletion of {0} went through after all: the vault is deleted. Its owner can restore it for a while."),

    /** [WaitingNotice.line]: a deletion you withdrew (kept the vault) is in the log after all. {0} the vault. */
    WAITING_FOUND_DELETED_AFTER_ALL("Your earlier deletion of {0} went through after all: the vault is deleted. Its owner can restore it for a while."),

    /** [WaitingNotice.line]: the deletion of a vault a stopped move made, dropped by the move, is in the log after all. {0} the vault. */
    WAITING_FOUND_HALF_MADE_DELETED("{0}, the new vault from a move that stopped, was deleted after all. Its owner can restore it for a while."),

    /** [WaitingNotice.line]: a change withdrawn or given up is in the log after all; [WaitingNotice.undo] names the way back. {0} the vault. */
    WAITING_FOUND_MADE_AFTER_ALL("Your earlier change to {0}, which andvari stopped sending, went through after all. Undo it if you don't want it."),

    /** [WaitingNotice.line]: a withdrawn change that never will be made (another entry took its place). {0} the vault. */
    WAITING_FOUND_NOT_MADE("Withdrawn. The change to {0} wasn't made, and it won't be."),

    /** [WaitingNotice.line]: a withdrawn change the vault's log does not hold as read now; it may still be made later. {0} the vault. */
    WAITING_FOUND_NOT_MADE_YET("Withdrawn. The change to {0} wasn't in the vault when andvari last read it. If it shows up later, andvari tells you."),

    /** [WaitingNotice.line]: given up after a day, known not made. {0} the vault. */
    WAITING_GIVEN_UP_NOT_MADE("Your change to {0} couldn't be saved: it waited more than a day, so andvari gave up. Make it again if you still need it."),

    /** [WaitingNotice.line]: given up after a day; not made at the last read, may still land. {0} the vault. */
    WAITING_GIVEN_UP_ABSENT("Your change to {0} couldn't be confirmed after more than a day, so andvari gave up. It wasn't in the vault when andvari last read it. If it shows up later, andvari tells you."),

    /** [WaitingNotice.line]: given up after a day, and nothing can be told of it. Never "nothing changed". {0} the vault. */
    WAITING_GIVEN_UP_CANNOT_TELL("Your change to {0} couldn't be confirmed after more than a day, so andvari gave up. andvari can't tell whether it was made. If it shows up later, andvari tells you."),

    /** [WaitingNotice.line]: a change sent again will never be made: another entry took its place. {0} the vault. */
    WAITING_FOUND_PLACE_TAKEN("Your change to {0} couldn't be saved: another change came first. Make it again if you still need it."),

    /** [WaitingNotice.line]: a change sent again was refused for good. {0} the vault. */
    WAITING_FOUND_REFUSED("The server didn't accept your change to {0}, so it wasn't made."),

    /**
     * [WaitingChange.line] for the person's deletion of a vault that the server's answer called stored, while the vault's
     * log as read here does not hold it: nothing is offered for it. No values.
     */
    WAITING_DELETE_SERVER_SAYS_STORED("The server says it has your deletion of this vault, but it doesn't show here yet. andvari makes no other change to this vault's members, owner or deletion until it does."),

    /** [WaitingResult.DELETE_REFUSED_CANNOT_TELL]. No values. */
    WAITING_DELETE_REFUSED_CANNOT_TELL("The server didn't accept the deletion this time, but an earlier try got no answer, so andvari can't tell whether the vault was deleted. andvari won't send it again, and will tell you if the deletion turns up."),

    /** [WaitingResult.MOVE_IN_PROGRESS]. No values. */
    WAITING_MOVE_IN_PROGRESS("A move of this vault is running, or the move's own deletion of it waits, so nothing was sent. Try again once the move has stopped or finished."),

    /** [VaultActionResult.OTHER_CHANGE_WAITS]: nothing was signed or sent, because another change of the vault waits. No values. */
    WAITING_OTHER_CHANGE_FIRST("Your change to this vault couldn't be saved: an earlier change you made on this device is still waiting to sync. Make it again once that has synced or been withdrawn."),

    /** [VaultActionResult.SENT_PLACE_READ_FIRST]: nothing was signed or sent, because an earlier change sent from here and let go of is not settled yet. No values. */
    WAITING_SENT_PLACE_READ_FIRST("Your change to this vault couldn't be saved yet: an earlier change may already have gone through, and andvari has to check first. Make this one again later."),

    /**
     * [WaitingNotice.line]: an addition was not sent again because its contact is gone, has another key or is no longer
     * compared, and an earlier send of it may have reached the server. {0} the vault.
     */
    WAITING_FOUND_CONTACT_CHANGED("Your addition to {0} couldn't be sent: the contact it names has changed or is gone from this device. An earlier try may have reached the server, so they may already be added. If they were, they'll show in {0}'s members as an unverified member, and you can remove them there."),

    /** [WaitingNotice.line]: as [WAITING_FOUND_CONTACT_CHANGED], where it was known not stored. {0} the vault. */
    WAITING_FOUND_CONTACT_CHANGED_NOT_MADE("Your addition to {0} couldn't be sent: the contact it names has changed or is gone from this device. It wasn't made."),

    /**
     * [WaitingNotice.line]: an addition held in the older grant form was let go, never sent again, and it was known not
     * stored. {0} the vault.
     */
    WAITING_FOUND_OLD_FORM_NOT_MADE("Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. Nothing in {0} changed, and the person wasn't added. Add them again now to share it with them."),

    /** As [WAITING_FOUND_OLD_FORM_NOT_MADE], where an earlier send of it may have reached the server. {0} the vault. */
    WAITING_FOUND_OLD_FORM("Your addition to {0} wasn't sent: you made it in an early test version of andvari, in a form this version no longer sends. An earlier try may have reached the server, so the person may already be added, but in that older form, which they can't open. If they were added, they'll show in {0}'s members: remove them, then add them again. Its items haven't changed."),

    /** [WaitingNotice.line]: a re-send refused by the server where an earlier send of it may have stored it. {0} the vault. */
    WAITING_FOUND_REFUSED_CANNOT_TELL("The server didn't accept your change to {0} when andvari sent it again, but an earlier try got no answer, so andvari can't tell whether it was made. andvari stopped trying. If it shows up later, andvari tells you."),

    /** [WaitingNotice.line]: a deletion that was given up (never withdrawn by the person) is in the log after all. {0} the vault. */
    WAITING_FOUND_GIVEN_UP_DELETED_AFTER_ALL("Your earlier deletion of {0} went through after all: the vault is deleted. Its owner can restore it for a while."),

    /** [WaitingNotice.line]: a deletion this device held was made, and the vault reads restored here since. {0} the vault. */
    WAITING_FOUND_DELETED_RESTORED_SINCE("A deletion of {0} that andvari kept to send went through, and the vault has been restored since. It's back among your vaults on this device."),

    /** [WaitingNotice.line]: a deletion this device held was made, and the vault's state here offers no restore. {0} the vault. */
    WAITING_FOUND_DELETED_NO_RESTORE("A deletion of {0} that andvari kept to send went through. This device can't offer to restore the vault now."),

    /**
     * [SharedVaultRow.frozenMoveClose]: what closing a move stopped on a frozen old vault does, said before the tap. {0} the
     * new vault's name, {1} the old vault's, {2} how many items were copied.
     */
    MOVE_FROZEN_CLOSE("The move didn't finish: “{1}” can't be changed on this device. Closing it leaves both vaults as they are: the {2} items copied are in “{0}”, “{1}” keeps what it held, and nothing more is moved or deleted."),
    MOVE_FROZEN_CLOSE_ONE("Closing this move leaves both vaults as they are: the item copied is in “{0}”, and “{1}” stays at its server with what it held, read-only on this device. This move sends, moves and deletes nothing more."),

    /** {0} items, in a count. */
    COUNT_ITEMS_MANY("{0} items"),

    /** One vault, in a count. */
    COUNT_VAULTS_ONE("1 vault"),

    /** {0} vaults, in a count. */
    COUNT_VAULTS_MANY("{0} vaults"),

    /** One file, in a count. */
    COUNT_FILES_ONE("1 file"),

    /** {0} files, in a count. */
    COUNT_FILES_MANY("{0} files"),

    /** The plain words that stand for a move's target vault whose name this device cannot read; never quoted. */
    NAME_THE_OTHER_VAULT("the other vault"),

    /** The plain words that stand for the vault an item is in, when its name cannot be read; never quoted. */
    NAME_ITS_VAULT("its vault"),

    /** The plain words that stand for an item with no name in a move's lines; never quoted. */
    NAME_THIS_ITEM("This item"),
    ;

    /** The design gives this key no sentence yet: [english] is empty until its sentence is final. */
    val reserved: Boolean get() = english.isEmpty()

    /**
     * This sentence with [values] in place of `{0}`, `{1}`, …: plain text, to be rendered as plain text. One pass over
     * the template, so a value that itself reads "{0}" (a name someone chose) is copied, never filled in again.
     */
    internal fun fill(values: List<String>): String {
        val out = StringBuilder(english.length + 32)
        var i = 0
        while (i < english.length) {
            val c = english[i]
            val close = if (c == '{') english.indexOf('}', i) else -1
            val index = if (close > i + 1) english.substring(i + 1, close).toIntOrNull() else null
            if (index != null && index in values.indices) {
                out.append(values[index])
                i = close + 1
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }
}

/**
 * One sentence of the design's copy as a screen shows it: which sentence, and the values it names, in the order of
 * its placeholders. Only core makes one, from values whose source the state's own fields state.
 */
class CopyLine internal constructor(
    val key: CopyKey,
    /** The values of `{0}`, `{1}`, … in [CopyKey.english]. Each is plain text. */
    val values: List<String>,
) {
    /** The design's sentence with the values filled in. Render it as plain text, never as markup. */
    val english: String get() = key.fill(values)

    internal companion object {
        fun of(key: CopyKey, vararg values: String): CopyLine = CopyLine(key, values.toList())
    }
}

/**
 * Lines that say a count in a slot, each with its own words for a count of one ("1 item", never "1 items"). The
 * one-form keeps the many-form's values, count included, and says only the others.
 */
internal val ONE_FORMS: Map<CopyKey, CopyKey> = mapOf(
    CopyKey.SIGN_OUT_UNSENT_LOST to CopyKey.SIGN_OUT_UNSENT_LOST_ONE,
    CopyKey.POLICY_COPY_REMOVED_AT_LEAST_LOST to CopyKey.POLICY_COPY_REMOVED_LOST_AT_LEAST_ONE,
    CopyKey.MOVE_OLD_VAULT_FROZEN to CopyKey.MOVE_OLD_VAULT_FROZEN_ONE,
    CopyKey.MOVE_FROZEN_CLOSE to CopyKey.MOVE_FROZEN_CLOSE_ONE,
    CopyKey.MOVE_HALF_MADE_KEPT to CopyKey.MOVE_HALF_MADE_KEPT_ONE,
    CopyKey.MOVE_KEPT_BESIDE_CHANGED to CopyKey.MOVE_KEPT_BESIDE_CHANGED_ONE,
    CopyKey.MOVE_KEPT_BESIDE_NO_REVISION to CopyKey.MOVE_KEPT_BESIDE_NO_REVISION_ONE,
    CopyKey.MOVE_KEPT_BESIDE_REFUSED to CopyKey.MOVE_KEPT_BESIDE_REFUSED_ONE,
    CopyKey.MOVE_STORED_DELETED_THERE to CopyKey.MOVE_STORED_DELETED_THERE_ONE,
    CopyKey.MOVE_STORED_DELETIONS_CARRIED to CopyKey.MOVE_STORED_DELETIONS_CARRIED_ONE,
    CopyKey.MOVE_STORED_DELETIONS_KEPT to CopyKey.MOVE_STORED_DELETIONS_KEPT_ONE,
    CopyKey.KIT_IDLE_WARNING_SHORT to CopyKey.KIT_IDLE_WARNING_SHORT_ONE,
)

/** This line for a count of [count]: its one-form ([ONE_FORMS]) at one, itself otherwise. */
internal fun CopyKey.forCount(count: Long): CopyKey = if (count == 1L) ONE_FORMS[this] ?: this else this

internal fun CopyKey.forCount(count: Int): CopyKey = forCount(count.toLong())

/** A count of items with its noun, for a line whose slot carries one: "1 item" at one, "{0} items" otherwise. */
internal fun countedItems(count: Int): String =
    if (count == 1) CopyKey.COUNT_ITEMS_ONE.english else CopyLine.of(CopyKey.COUNT_ITEMS_MANY, count.toString()).english

/** The many-form of a one-form ([ONE_FORMS]); any other line itself. For a check of which line a state holds. */
internal fun CopyKey.manyForm(): CopyKey = ONE_FORMS.entries.firstOrNull { it.value == this }?.key ?: this
