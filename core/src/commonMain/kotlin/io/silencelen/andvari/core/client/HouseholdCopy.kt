package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoUnavailableException
import kotlinx.io.IOException

/**
 * HouseholdCopy — the shared household-voice error canon for the NATIVE clients, and the
 * Kotlin twin of the web canon (`web/src/ui/errors.ts` + its per-screen mappers:
 * `Welcome.tsx` sign-in/unlock ladders + `enrollError`, `Recover.tsx`
 * `verifyErrorMessage`/`resetErrorMessage`, `web/src/crypto/keys.ts` `WEAK_KDF_MESSAGE`)
 * and of `extension/src/errors.ts`.
 *
 * UI-audit #23 (docs/design/2026-07-12-frontend-ui-audit.md): the native apps rendered raw
 * wire/exception text to non-technical family members at their most fragile moments —
 * [AndvariApi.errorFrom] builds [ApiException] carrying the SERVER'S raw `message`, and
 * ~13 android/desktop sites did `t.message ?: "something went wrong"`. The server message
 * is debugging detail ("authentication failed", "cursor predates retained history",
 * SQL-ish constraint text on a bad day) — never copy. Web/extension solved this with a
 * copy canon; this object is that canon for android + desktop: map the error's CODE (or
 * its exception TYPE) to a warm, honest, jargon-free sentence, and NEVER return the raw
 * `message` of any exception.
 *
 * House rules (mirror the web/extension canon):
 *  - No mapper here ever returns `t.message` — not even a fragment of it. A curated
 *    sentence per code/type, a curated fallback for everything else.
 *  - "Can't reach the server" (transport, [IOException]) is kept distinct from "the
 *    server said no" ([ApiException]) — never blame the network for a refusal or the
 *    user's password for a network blip (web `errors.ts` `net()` rationale).
 *  - Security faults never soften: an identity-key mismatch (pubkey substitution,
 *    spec 01 §5) and a weakened-KDF push (H1, spec 05 T1) each keep their distinct
 *    warning — they must never read as "wrong password" or "try again".
 *  - Every sentence is pinned verbatim by HouseholdCopyTest (the extension
 *    `errors.test.ts` idiom), so cross-client copy drift fails a test instead of
 *    confusing a family member.
 *
 * CROSS-CLIENT TWINS (byte-equal on purpose; editing one side is a deliberate twin-side
 * change — update the listed source AND its pin test together):
 *  - [UNREACHABLE]                    ← web/src/ui/errors.ts UNREACHABLE + extension/src/errors.ts UNREACHABLE
 *  - [WRONG_EMAIL_OR_PASSWORD]        ← web Welcome.tsx sign-in 401 + extension unlockErrorCopy("bad_credentials")
 *  - [WRONG_EMAIL_PASSWORD_OR_CODE]   ← web Welcome.tsx sign-in 401 (after a TOTP attempt)
 *  - [SIGN_IN_FAILED]                 ← web Welcome.tsx sign-in terminal + extension unlockErrorCopy("unknown")
 *  - [SIGN_IN_SERVER_PROBLEM]         ← web Welcome.tsx sign-in ApiError + extension unlockErrorCopy("server_error")
 *  - [UNLOCK_SERVER_PROBLEM]          ← web Welcome.tsx unlock-gate ApiError ("your password may be fine")
 *  - [SESSION_EXPIRED]                ← web Welcome.tsx unlock-gate 401
 *  - [WRONG_MASTER_PASSWORD]          ← web Welcome.tsx unlock-gate terminal
 *  - [PUBLIC_LOGIN_REQUIRES_TOTP]     ← web Welcome.tsx sign-in "public_login_requires_totp"
 *  - [IDENTITY_MISMATCH]              ← web account.ts IdentityMismatchError message + extension unlockErrorCopy("identity_mismatch")
 *  - [ACCOUNT_KEYS_DAMAGED]           ← web account.ts VAULT_KEYS_DAMAGED + extension unlockErrorCopy("keys_damaged")
 *  - [WEAK_KDF_ACTION]                ← web crypto/keys.ts WEAK_KDF_MESSAGE
 *  - [WEAK_KDF_SIGN_IN]               ← extension/src/errors.ts weakened-KDF row (unlock/sign-in/enroll ladders)
 *  - [SERVER_PROBLEM]                 ← web Recover.tsx verifyErrorMessage/resetErrorMessage ApiError branch
 *  - [SAVE_FAILED]                    ← extension saveErrorCopy("failed")
 *  - [replayDeniedNotice]             ← web Vault.tsx noticeBody "replay-denied" (BOTH count
 *    branches; web carries them as template literals, pinned byte-equal against this file's
 *    literals by web/src/ui/vault-copy.test.ts)
 *
 * NATIVE-PINNED (sentences the natives already show today, promoted here byte-equal so
 * next-wave adoption is a zero-copy-diff swap; the android/desktop friendlyError maps and
 * autofill `friendly()` helpers are the prior source):
 *  - [WEAK_KDF_SIGN_IN] (both natives' H1 branch — and, since audit H122, the byte-twin of
 *    extension/src/errors.ts's weakened-KDF row: all three canons end "contact your admin.",
 *    the word the [IDENTITY_MISMATCH] twin and every other admin-facing sentence already use;
 *    this KDoc once called the extension's "admin" a deliberate popup-brevity variant, which
 *    was the story that let the three copies drift),
 *  - [TOO_MANY_REQUESTS], the ten vault-lifecycle rows inside [forError]'s code map,
 *  - [SAVE_OFFLINE] (SaveConfirmActivity), [SYNC_OFFLINE] (desktop manual refresh),
 *  - [SESSION_EXPIRED_AUTOFILL] + [UNLOCK_OFFLINE_NO_KEYS] (android autofill activities —
 *    exposed as constants for that lane; no mapper returns them because only the autofill
 *    overlay, rendered inside ANOTHER app, may say "open andvari"),
 *  - [BAD_TOTP_CODE] (desktop wording, deliberately unifying android's shorter variant).
 *
 * ENROLLMENT CODES ARE NO LONGER SURFACE-SPECIFIC (audit F26). They used to be — this KDoc
 * said so — and the result was a three-way split where web and desktop each hand-wrote the
 * table and android wrote none at all, so a family member whose invite QR was scanned twice
 * got "try again, and update andvari if it keeps happening" on the phone (false on both
 * counts) and a one-tap fix on the laptop. The ten [Service.register] refusal rows now live
 * ONCE, in [apiCopy]'s code map below, and every client reads them; [forEnrollError] is the
 * enroll surface's named seam. A lane may still map ITS OWN codes first and delegate the rest
 * here (the desktop move flow's gesture exceptions do this) — what it may not do is re-write a
 * row that already exists here. Callers should keep catching [UpgradeRequiredException] for the
 * blocking platform-specific upgrade screen; the [UPGRADE_REQUIRED] sentence below is only the
 * honest inline fallback when a 426 reaches a generic error slot.
 */
object HouseholdCopy {

    // ---- canonical sentences (see the twin table above) ----

    /** TWIN of web/src/ui/errors.ts UNREACHABLE + extension/src/errors.ts UNREACHABLE. */
    const val UNREACHABLE = "Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again."

    /** The one neutral, retryable terminal — never a raw `.message`. */
    const val SOMETHING_WENT_WRONG = "Something went wrong — please try again."

    /** TWIN of web Recover.tsx's ApiError branch (the context-free "server said no"). */
    const val SERVER_PROBLEM = "The server had a problem answering — try again in a moment."

    /** TWIN of web Welcome.tsx unlock-gate 401. */
    const val SESSION_EXPIRED = "Session expired — sign in again."

    /** Android autofill variant (SaveConfirmActivity/AutofillUnlockActivity today): rendered
     *  inside ANOTHER app, so it must point the user back to andvari. For that lane only. */
    const val SESSION_EXPIRED_AUTOFILL = "Session expired — open andvari and sign in again."

    /** NATIVE-PINNED: both natives' 429 sentence (friendlyError). */
    const val TOO_MANY_REQUESTS = "Too many requests — please wait a bit and try again."

    /** Platform-neutral inline 426. The BLOCKING upgrade screens keep their platform copy
     *  (android: devstore; desktop: /downloads) — catch [UpgradeRequiredException] first. */
    const val UPGRADE_REQUIRED = "This andvari server requires a newer version of the app — update andvari, then try again."

    /** TWIN of web account.ts IdentityMismatchError + extension "identity_mismatch": a
     *  tampering signal (spec 01 §5) — NEVER softened into wrong-password or retry copy. */
    const val IDENTITY_MISMATCH = "Server identity key mismatch — possible tampering. Do not proceed; contact your admin."

    /**
     * TWIN of web `vault/account.ts` VAULT_KEYS_DAMAGED (rendered by web's sign-in + unlock ladders)
     * and of the extension's `keys_damaged` unlock row — byte-identical on all three canons.
     *
     * Audit H67: [VaultKeyDamagedException] — the account's server-stored `wrappedUvk` is not a
     * well-formed envelope (undecodable base64url, too short, or an envelope version/AEAD alg this
     * build does not know). Structurally refused BEFORE the password's wrap key is applied, so it is
     * NOT a credentials verdict: a partial DB restore, or a newer server serving a v2 envelope to an
     * old client, used to read as "Wrong email or master password" on every device — the household
     * member then resets a working password and reaches for their recovery secret. The sentence
     * therefore (a) names the real cause, (b) says sign-in cannot continue — this is TERMINAL, the
     * same blob fails identically forever, so it must not invite a retry — and (c) points at the only
     * two things that help. It never softens, exactly like [IDENTITY_MISMATCH] two rows up.
     */
    const val ACCOUNT_KEYS_DAMAGED = "This account's stored keys are damaged or from a newer version, so sign-in cannot continue. Contact your admin or restore from a backup."

    /** TWIN of web crypto/keys.ts WEAK_KDF_MESSAGE (H1, spec 05 T1) — the general-context
     *  variant ("The action was blocked"): password change, sync, any non-sign-in surface.
     *  "contact your admin." — the house word (see [WEAK_KDF_SIGN_IN]); web's copy moved with it. */
    const val WEAK_KDF_ACTION = "This server sent weakened security settings for your master password. The action was blocked to protect you — contact your admin."

    /** TWIN of extension/src/errors.ts's weakened-KDF row (unlock/sign-in/enroll ladders) and
     *  both natives' H1 sentence — the sign-in/unlock-context variant. Byte-equal on all three
     *  canons since audit H122 ("admin", never "administrator": the identity-mismatch twin two
     *  rows up already said "admin" everywhere, so the split was a slip, not a choice). This is
     *  the sentence the house rules say must never soften — pinned verbatim on every side. */
    const val WEAK_KDF_SIGN_IN = "This server sent weakened security settings for your master password. Sign-in was blocked to protect you — contact your admin."

    /**
     * NATIVE-ONLY (audit H15): the platform's libsodium binding did not LOAD — the JVM/Android
     * `createCryptoProvider()` actual wraps that failure in [CryptoUnavailableException]. Web has
     * no native layer, so this row has no web twin by construction. It is a PERMANENT, LOCAL
     * failure (a noexec/unwritable temp dir, a missing VCRUNTIME/UCRT, AV quarantine of the
     * extracted DLL, an unknown platform) that used to fall into the `else` branch of every
     * ladder and read as "Sign-in failed. Please try again." / "Couldn't unlock — please try
     * again." — the two hypotheses a password manager must never induce ("I forgot my
     * password", "the server is broken"). The sentence therefore names the real cause, says
     * outright that retrying and the password are not the issue, and points at the only two
     * things that can help. Desktop's blocking startup state (its self-check already computes
     * this verdict) may say more — the diagnostic.log path — but must not say less.
     */
    const val CRYPTO_UNAVAILABLE = "andvari couldn't start its encryption library on this device, so it can't sign in — this is not a password problem, and trying again won't help. Reinstall andvari; if it keeps happening, tell whoever set up your server."

    /** TWIN of web Welcome.tsx unlock-gate terminal (crypto throw = bad secret). */
    const val WRONG_MASTER_PASSWORD = "Wrong master password."

    /** TWIN of web Welcome.tsx sign-in 401 + extension "bad_credentials". */
    const val WRONG_EMAIL_OR_PASSWORD = "Wrong email or master password."

    /** TWIN of web Welcome.tsx sign-in 401 after a one-time code was submitted. */
    const val WRONG_EMAIL_PASSWORD_OR_CODE = "Wrong email, master password, or one-time code."

    /** TWIN of web Welcome.tsx sign-in terminal + extension "unknown". */
    const val SIGN_IN_FAILED = "Sign-in failed. Please try again."

    /** TWIN of web Welcome.tsx sign-in ApiError branch + extension "server_error". */
    const val SIGN_IN_SERVER_PROBLEM = "The server had a problem answering — your details may be fine. Try again in a moment."

    /** TWIN of web Welcome.tsx unlock-gate ApiError branch (password-only form, so
     *  "password", not "details"). */
    const val UNLOCK_SERVER_PROBLEM = "The server had a problem answering — your password may be fine. Try again in a moment."

    /** Unlock terminal for a Throwable web can never see there: web's unlock structure
     *  guarantees only a crypto throw reaches its terminal (hence WRONG_MASTER_PASSWORD);
     *  a general Throwable mapper must not blame the password for an arbitrary failure. */
    const val UNLOCK_FAILED = "Couldn't unlock — please try again."

    /** TWIN of web Welcome.tsx "public_login_requires_totp" (spec 03 §2 break-glass — only
     *  an armed opt-in break-glass twin origin answers this; single-origin instances never do). */
    const val PUBLIC_LOGIN_REQUIRES_TOTP = "This account doesn't have two-factor sign-in turned on, and this address only accepts accounts that do. Connect from inside (VPN/LAN), turn it on in Settings, then retry."

    /** Native sign-in fallback for `totp_required` reaching an error slot (both natives
     *  normally handle it as control flow — reveal the code field — before mapping). */
    const val TOTP_CODE_NEEDED = "This account needs a one-time code — enter the code from your authenticator app."

    /** NATIVE-PINNED: desktop totpOp's wording, unifying android's "That code didn't
     *  match — try again." (the authenticator hint is the actionable half). */
    const val BAD_TOTP_CODE = "That code isn't right — check your authenticator and try again."

    /** NATIVE-PINNED: the offline-save SUCCESS sentence (G23; audit 2026-09-13 H17/H18).
     *  Rendered by the natives ONLY when [SyncEngine.saveWithUploads]/[SyncEngine.remove]
     *  return [SaveOutcome.QUEUED] — i.e. the row sits in a DURABLE queue and the list already
     *  shows it — so it must not claim failure or invite a re-save (a retry of a new-item
     *  save mints a fresh itemId and the item lands twice). It is NEVER the mapping of a
     *  thrown IOException any more: a throw now means the write was NOT queued — the
     *  in-memory cache (desktop before consent, org-forbid mode) frees its queue at the
     *  next lock, and an upload that died offline never enqueued anything — and rendering
     *  "queued" over that was a false safety claim. See [SAVE_FAILED_OFFLINE]. */
    const val SAVE_OFFLINE = "Offline — your save is queued and will finish when you're connected."

    /** H17: the honest offline-save FAILURE line — [forSaveError]'s IOException row. The
     *  editor stays open with the typed fields; nothing was queued. TWIN in spirit of web's
     *  "Save failed — nothing was changed." on a NullCache (store.ts mayQueue=false). */
    const val SAVE_FAILED_OFFLINE = "Offline — this couldn't be saved. Try again when you're connected."

    /** The save's answer when a change over an item changed in two places waits because the server refused (`403`) to
     *  show the item's earlier versions ([SaveOutcome.KEPT_VERSIONS_REFUSED]): kept on this device and sent at a later
     *  sync, so never the offline line. The item engine's words for the same case, byte for byte. */
    const val SAVE_KEPT_VERSIONS_REFUSED = "Saved on this device. The change isn't sent yet: the server didn't let andvari read this item's earlier versions first. andvari tries again later by itself."

    /** H03: the server's per-row `rejected` verdict for a put whose attachment refs no longer
     *  resolve (`unknown_attachment` / `attachment_mismatch`). A permanent refusal — never
     *  "try again": the same put fails identically forever. The fix is in the user's hands. */
    const val SAVE_REJECTED_ATTACHMENT = "The server refused this save — an attachment it references is no longer there. Remove that attachment, then save again."

    /** TWIN of extension saveErrorCopy("failed") — retryable, no jargon. */
    const val SAVE_FAILED = "Could not save — try again."

    /** INV-WRITE-KEY (root cause A §8.2, branch A6): the vault's key is not verified yet, so nothing is saved
     *  into it. The review card ("Review your shared vaults") is where the member accepts it or leaves. */
    const val VAULT_NOT_VERIFIED = "This shared vault isn't verified on this device yet, so it is read-only. Review it under Shared vaults first."

    /** Sharing review 2026-11 (item 4): a vault is handed only to someone verified on this device, with the key the
     *  server serves now ([MemberNotVerifiedException] from the engine). */
    const val MEMBER_NOT_VERIFIED = "Verify them on this device first, by comparing codes with them in person or on a call you trust."

    /** INV-EDIT (root cause A §5.1, branch A1b): the item now lives in another vault than the one its editor opened on.
     *  Nothing is saved and nothing is re-targeted. TWIN of web `ItemChangedVaultsError`, byte-equal (vault-copy.test.ts). */
    const val ITEM_CHANGED_VAULTS = "This item changed vaults; reopen it."

    /** A6b carry-forward (A1b): a reauth against a session whose salt is stale (a password change or KDF upgrade since
     *  this unlock) can never verify. TWIN of web `ReauthStaleSessionError`, byte-equal (vault-copy.test.ts). */
    const val REAUTH_STALE_SESSION = "Lock and unlock andvari, then try again."

    /** The A6b "You own <vault>?" reauth: the password does not open this account's key. TWIN of web `ReauthFailedError`. */
    const val REAUTH_FAILED = "That master password isn't right."

    /** A9 review LOW-2: a default save, import or copy while no personal vault is in force (the designation is still a
     *  proposal, or none exists) — the item needs an explicit destination. TWIN of web `NoPersonalVaultError`, byte-equal. */
    const val NO_PERSONAL_VAULT = "Choose a vault for this item."

    /** NATIVE-PINNED: desktop manual-refresh offline notice — reassuring (cached data is
     *  still on screen), so sync flows prefer it over the bare [UNREACHABLE]. */
    const val SYNC_OFFLINE = "Can't reach the server right now — showing what's synced on this device."

    /** Sync fallback: honest about the operation, silent about internals. */
    const val SYNC_FAILED = "Sync didn't finish — please try again."

    /** Local file read/parse failed (import picks, attachment picks) — the bytes never
     *  reached the network, so this must not send anyone VPN-debugging. */
    const val FILE_READ_FAILED = "Couldn't read that file — try choosing it again."

    /** NATIVE-PINNED: AutofillUnlockActivity's offline-with-no-cached-keys sentence. For
     *  that lane (it knows the cache state); [forUnlockError] itself maps IO → [UNREACHABLE]. */
    const val UNLOCK_OFFLINE_NO_KEYS = "Offline, and no saved keys — open andvari once while online."

    /**
     * ANDROID-ONLY (audit F27), for that lane the way [SESSION_EXPIRED_AUTOFILL] is: Android's
     * network security config bans cleartext to everything but loopback, so OkHttp refuses a
     * plain-`http://` LAN server with `java.net.UnknownServiceException` — an IOException, which
     * the mappers below would otherwise read as [UNREACHABLE] ("check your connection… and your
     * VPN"). That sent self-hosters debugging a network that was never dialled, while the SAME
     * address works on desktop (the ktor Java engine has no such policy). The refusal is the
     * PLATFORM's, permanent, and fixable only one way, so it says exactly that. Mapped by the
     * android surface (AndvariViewModel's `cleartextBlockedCopy`); desktop must NOT use it —
     * UNREACHABLE is the truth there.
     */
    const val CLEARTEXT_BLOCKED = "Android blocks unencrypted http:// connections to other devices — put your server behind https (a reverse proxy, or Tailscale Serve), then try again."

    // ---- vault-lifecycle disclosure (not an error: a limitation the user must hear BEFORE it bites) ----

    /**
     * TWIN of web Vault.tsx's Trash header sentence: what a restore brings back. The server keeps a
     * deleted item's files while it is in the trash (spec 02 §6), and a restore through the item
     * engine names them and binds them again. A file an older server removed at the delete is left
     * out of the restore and said then
     * ([io.silencelen.andvari.core.app.content.ContentCopy.trashRestoredWithoutFiles]).
     * The Trash header is byte-equal on every client.
     */
    const val TRASH_RESTORE_BRINGS_FILES = "Restoring an item brings its attached files back too."

    // ---- lifecycle-notice copy (spec 03 §11) ----

    /**
     * Security review 2026-10, root cause A §3.1: a grant row carried a seal (which the server can
     * mint) whose key differs from the one wrapped under this account's own UVK. The client kept
     * its own key and refused the seal; nothing was lost, so the copy says so, and names the one
     * party who can look at the server. Danger tone on every surface. TWIN of web Vault.tsx
     * noticeBody "vk-mismatch", byte-equal, pinned by web/src/ui/vault-copy.test.ts.
     */
    fun vkMismatchNotice(vaultName: String): String =
        "The server sent a key for “$vaultName” that doesn't match the one saved for your account. andvari kept your own key and ignored the other. Tell your admin — the server may be misbehaving."

    /**
     * Root cause A §3.1: this account's own UVK wrap of a vault key is present and does not open,
     * so the vault stays closed rather than fall back to a seal the server could have minted. The
     * vault's name cannot be decrypted without its key, hence no name. TWIN of web Vault.tsx
     * noticeBody "key-unreadable", byte-equal, pinned by web/src/ui/vault-copy.test.ts.
     */
    const val KEY_UNREADABLE_NOTICE: String =
        "The key for one of your vaults is unreadable — tell your admin. The copy saved for your account is damaged or was replaced, so that vault stays closed rather than open with a key the server could have made."

    /**
     * Security review 2026-10 (plugin scan F1; branch A10): the server sent rows whose ids are not ids (a line break,
     * a record delimiter, a second id inside one); they were refused at the wire and never stored. Danger tone; no
     * vault name (nothing in such a row is trusted). TWIN of web Vault.tsx noticeBody "bad-id", byte-equal, pinned by
     * web/src/ui/vault-copy.test.ts.
     */
    const val BAD_ID_NOTICE: String =
        "The server sent records with malformed ids. andvari ignored them and kept your vaults as they were. Tell your admin — the server may be misbehaving."

    /**
     * Root cause A §5.1 INV-HOME (branch A1b): the server sent an item under another vault than the one this device holds
     * it in; it was not applied (quarantined), once per pull. Danger tone. TWIN of web Vault.tsx noticeBody
     * "wrong-vault", byte-equal, pinned by web/src/ui/vault-copy.test.ts.
     */
    const val WRONG_VAULT_NOTICE: String =
        "The server sent an item under the wrong vault. andvari kept the item where it was and ignored the other copy. Tell your admin — the server may be misbehaving."

    // ---- an item row below this device's mark (notice kind `item-replay`) ----
    // One constant per form, byte for byte as approved. {0}: the item's name, the
    // count, or the vault's name; in the vault forms with a count, {0} is the count and {1} the vault's name. The item
    // engine's notice shows on its vault, so it takes the forms without a vault; the sync engine's (both autofills) may
    // be listed elsewhere, so it takes the vault forms, and the forms without a vault when the vault's name is blank.
    // Reasons older and set-aside are warnings; deleted and older-won are plain notices.

    /** older (keep-held), one item, named. */
    const val ITEM_REPLAY_OLDER_NAMED: String =
        "The server sent an older version of “{0}” as if it were new. andvari didn't show it and kept the newer version on this device. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older (keep-held), one item, its name not known. */
    const val ITEM_REPLAY_OLDER_UNNAMED: String =
        "The server sent an older version of an item as if it were new. andvari didn't show it and kept the newer version on this device. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older (keep-held), {0} items. */
    const val ITEM_REPLAY_OLDER_MANY: String =
        "The server sent older versions of {0} items as if they were new. andvari didn't show them and kept the newer versions on this device. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older (keep-held), one item in the vault {0}. */
    const val ITEM_REPLAY_OLDER_VAULT_ONE: String =
        "The server sent an older version of an item in “{0}” as if it were new. andvari didn't show it and kept the newer version on this device. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older (keep-held), {0} items in the vault {1}. */
    const val ITEM_REPLAY_OLDER_VAULT_MANY: String =
        "The server sent older versions of {0} items in “{1}” as if they were new. andvari didn't show them and kept the newer versions on this device. The server may be misbehaving: if it happens again, ask the server's admin."

    /** deleted (keep-deleted), one item, named. */
    const val ITEM_REPLAY_DELETED_NAMED: String =
        "The server sent a change to “{0}” after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. “{0}” stays deleted on this device. If you need it back, look for it in the trash on this device."

    /** deleted (keep-deleted), one item, its name not known. */
    const val ITEM_REPLAY_DELETED_UNNAMED: String =
        "The server sent a change to an item after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. The item stays deleted on this device. If you need it back, look for it in the trash on this device."

    /** deleted (keep-deleted), {0} items. */
    const val ITEM_REPLAY_DELETED_MANY: String =
        "The server sent changes to {0} items after they were deleted. The changes may have been made on another device before the delete, or in an older version of andvari. The items stay deleted on this device. If you need them back, look for them in the trash on this device."

    /** deleted (keep-deleted), one item in the vault {0}. */
    const val ITEM_REPLAY_DELETED_VAULT_ONE: String =
        "The server sent a change to an item in “{0}” after it was deleted. The change may have been made on another device before the delete, or in an older version of andvari. The item stays deleted on this device. If you need it back, look for it in the trash on this device."

    /** deleted (keep-deleted), {0} items in the vault {1}. */
    const val ITEM_REPLAY_DELETED_VAULT_MANY: String =
        "The server sent changes to {0} items in “{1}” after they were deleted. The changes may have been made on another device before the delete, or in an older version of andvari. The items stay deleted on this device. If you need them back, look for them in the trash on this device."

    /** older-won (conflict-copy-held), one item, named. */
    const val ITEM_REPLAY_OLDER_WON_NAMED: String =
        "“{0}” now shows a change made on another device to an older version. Nothing is lost: this device's newer version is saved as a copy beside it."

    /** older-won (conflict-copy-held), one item, its name not known. */
    const val ITEM_REPLAY_OLDER_WON_UNNAMED: String =
        "An item now shows a change made on another device to an older version. Nothing is lost: this device's newer version is saved as a copy beside it."

    /** older-won (conflict-copy-held), {0} items. */
    const val ITEM_REPLAY_OLDER_WON_MANY: String =
        "{0} items now show changes made on other devices to older versions. Nothing is lost: this device's newer versions are saved as copies beside them."

    /** older-won (conflict-copy-held), one item in the vault {0}. */
    const val ITEM_REPLAY_OLDER_WON_VAULT_ONE: String =
        "An item in “{0}” now shows a change made on another device to an older version. Nothing is lost: this device's newer version is saved as a copy beside it."

    /** older-won (conflict-copy-held), {0} items in the vault {1}. */
    const val ITEM_REPLAY_OLDER_WON_VAULT_MANY: String =
        "{0} items in “{1}” now show changes made on other devices to older versions. Nothing is lost: this device's newer versions are saved as copies beside them."

    /** older, set aside (nothing held), one item: never named. */
    const val ITEM_REPLAY_SET_ASIDE_ONE: String =
        "The server sent an older version of an item as if it were new. andvari didn't show it. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older, set aside (nothing held), {0} items. */
    const val ITEM_REPLAY_SET_ASIDE_MANY: String =
        "The server sent older versions of {0} items as if they were new. andvari didn't show them. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older, set aside (nothing held), one item in the vault {0}. */
    const val ITEM_REPLAY_SET_ASIDE_VAULT_ONE: String =
        "The server sent an older version of an item in “{0}” as if it were new. andvari didn't show it. The server may be misbehaving: if it happens again, ask the server's admin."

    /** older, set aside (nothing held), {0} items in the vault {1}. */
    const val ITEM_REPLAY_SET_ASIDE_VAULT_MANY: String =
        "The server sent older versions of {0} items in “{1}” as if they were new. andvari didn't show them. The server may be misbehaving: if it happens again, ask the server's admin."

    /** The press on a set-aside notice when it offers the item's history. */
    const val ITEM_REPLAY_SEE_EARLIER_VERSIONS: String = "See earlier versions"

    /**
     * The item engine's line for an `item-replay` notice (shown on its vault): [reason] `older` ([setAside]: rows set aside
     * with nothing held), `deleted` or `older-won`; [count] items; [itemName] when it counts one. With whether it is a warning.
     */
    fun itemReplayNotice(reason: String?, setAside: Boolean, count: Int, itemName: String?): Pair<String, Boolean> {
        val name = itemName?.takeIf { it.isNotBlank() && count <= 1 }
        val many = count > 1
        val n = count.toString()
        return when {
            reason == ItemReplayReasons.DELETED -> Pair(
                if (many) fillSlots(ITEM_REPLAY_DELETED_MANY, n) else if (name != null) fillSlots(ITEM_REPLAY_DELETED_NAMED, name) else ITEM_REPLAY_DELETED_UNNAMED,
                false,
            )
            reason == ItemReplayReasons.OLDER_WON -> Pair(
                if (many) fillSlots(ITEM_REPLAY_OLDER_WON_MANY, n) else if (name != null) fillSlots(ITEM_REPLAY_OLDER_WON_NAMED, name) else ITEM_REPLAY_OLDER_WON_UNNAMED,
                false,
            )
            setAside -> Pair(if (many) fillSlots(ITEM_REPLAY_SET_ASIDE_MANY, n) else ITEM_REPLAY_SET_ASIDE_ONE, true)
            else -> Pair(
                if (many) fillSlots(ITEM_REPLAY_OLDER_MANY, n) else if (name != null) fillSlots(ITEM_REPLAY_OLDER_NAMED, name) else ITEM_REPLAY_OLDER_UNNAMED,
                true,
            )
        }
    }

    /**
     * The sync engine's line for an `item-replay` notice (it may be listed outside the vault, and knows no item's name):
     * the vault forms naming [vaultName], or the forms without a vault when that name is blank. With whether it is a warning.
     */
    fun itemReplayVaultNotice(reason: String?, setAside: Boolean, count: Int, vaultName: String): Pair<String, Boolean> {
        if (vaultName.isBlank()) return itemReplayNotice(reason, setAside, count, null)
        val many = count > 1
        val n = count.toString()
        val (one, more, warning) = when {
            reason == ItemReplayReasons.DELETED -> Triple(ITEM_REPLAY_DELETED_VAULT_ONE, ITEM_REPLAY_DELETED_VAULT_MANY, false)
            reason == ItemReplayReasons.OLDER_WON -> Triple(ITEM_REPLAY_OLDER_WON_VAULT_ONE, ITEM_REPLAY_OLDER_WON_VAULT_MANY, false)
            setAside -> Triple(ITEM_REPLAY_SET_ASIDE_VAULT_ONE, ITEM_REPLAY_SET_ASIDE_VAULT_MANY, true)
            else -> Triple(ITEM_REPLAY_OLDER_VAULT_ONE, ITEM_REPLAY_OLDER_VAULT_MANY, true)
        }
        return Pair(if (many) fillSlots(more, n, vaultName) else fillSlots(one, vaultName), warning)
    }

    /** The reasons of an `item-replay` notice ([io.silencelen.andvari.core.client.items.ItemCounter]'s, named here for the copy). */
    private object ItemReplayReasons {
        const val DELETED = io.silencelen.andvari.core.client.items.ItemCounter.REASON_DELETED
        const val OLDER_WON = io.silencelen.andvari.core.client.items.ItemCounter.REASON_OLDER_WON
    }

    // ---- a delete the server refused, as the item had been changed elsewhere first (kind `item-delete-refused`) ----
    // One constant per form, byte for byte as approved: the twins of the item engine's CopyKey entries
    // NOTICE_ITEM_DELETE_REFUSED_*. {0}: the item's name, the vault's name, or the count; where a form names a vault
    // after an item's name or a count, {1} is the vault's name. The forms without a vault are for a vault whose name is
    // blank.

    /** One item, named, in the vault {1}. */
    const val ITEM_DELETE_REFUSED_ONE: String =
        "“{0}” in “{1}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."

    /** One item whose name is not known, in the vault {0}. */
    const val ITEM_DELETE_REFUSED_UNNAMED: String =
        "An item in “{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."

    /** {0} items in the vault {1}. */
    const val ITEM_DELETE_REFUSED_MANY: String =
        "{0} items in “{1}” weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone."

    /** One item, named, in a vault with no name to show. */
    const val ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME: String =
        "“{0}” wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."

    /** One item whose name is not known, in a vault with no name to show. */
    const val ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME: String =
        "An item wasn't deleted: it had been changed elsewhere. It's back with that change. Delete it again if you still want it gone."

    /** {0} items in a vault with no name to show. */
    const val ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME: String =
        "{0} items weren't deleted: they had been changed elsewhere. They're back with those changes. Delete them again if you still want them gone."

    /**
     * The sync engine's line for an `item-delete-refused` notice (not a warning): [count] deletes the server refused in
     * the vault [vaultName], naming [itemName] where it counts one and the name is known; the forms without a vault when
     * [vaultName] is blank.
     */
    fun itemDeleteRefusedNotice(count: Int, itemName: String?, vaultName: String): String {
        val name = itemName?.takeIf { it.isNotBlank() && count <= 1 }
        val n = count.toString()
        if (vaultName.isBlank()) {
            return when {
                count > 1 -> fillSlots(ITEM_DELETE_REFUSED_MANY_NO_VAULT_NAME, n)
                name != null -> fillSlots(ITEM_DELETE_REFUSED_ONE_NO_VAULT_NAME, name)
                else -> ITEM_DELETE_REFUSED_UNNAMED_NO_VAULT_NAME
            }
        }
        return when {
            count > 1 -> fillSlots(ITEM_DELETE_REFUSED_MANY, n, vaultName)
            name != null -> fillSlots(ITEM_DELETE_REFUSED_ONE, name, vaultName)
            else -> fillSlots(ITEM_DELETE_REFUSED_UNNAMED, vaultName)
        }
    }

    /** [template] with each `{n}` slot replaced by [args]`[n]` in one pass, so a value is never read as a slot itself. */
    private fun fillSlots(template: String, vararg args: String): String {
        val out = StringBuilder(template.length + 32)
        var i = 0
        while (i < template.length) {
            val c = template[i]
            if (c == '{' && i + 2 < template.length && template[i + 2] == '}' && template[i + 1] in '0'..'9') {
                out.append(args.getOrElse(template[i + 1] - '0') { "" })
                i += 3
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    /**
     * Root cause A §1.6 (branch A6): a vault grant this client adopted after verifying it against the PINNED
     * contact who signed it. [byLabel] is that contact's label (null for a legacy add: no sender was
     * authenticated, so nobody is named). Calm. TWIN of web Vault.tsx noticeBody "added".
     */
    fun addedNotice(vaultName: String, byLabel: String?): String =
        if (byLabel.isNullOrBlank()) "You were added to “$vaultName”." else "You were added to “$vaultName” by $byLabel."

    /**
     * Root cause A §1.4 (branch A6): a vault grant failed verification: addressed to someone else, for another
     * vault, signed by someone other than the sender it names, a bad signature, a field that does not open or
     * parse, or a verified grant carrying a different key than the one held (the held key is kept). Nothing was
     * adopted or switched; the vault's name may be unknown. Danger tone. TWIN of web
     * Vault.tsx noticeBody "grant-anomaly".
     */
    /**
     * The `vk_mismatch` grant anomaly (A6 review MED-2, re-review LOW-C): a verified grant named a different key
     * than the one this device holds or vouched for; the held key was kept. It includes the recovery path, because
     * a key vouched for before the upgrade can itself be the wrong one. TWIN of web Vault.tsx, byte-equal.
     */
    const val GRANT_VK_MISMATCH_NOTICE: String =
        "A shared-vault invitation named a different key than the one this device already trusts for that vault, so andvari kept its own key and changed nothing. If the vault looks wrong or empty, leave it and ask its owner to add you again (the key this device trusted before the upgrade may itself be the wrong one), and tell your admin — the server may be misbehaving."

    /** The grant-anomaly copy for a verdict [reason] (`vk_mismatch` has its own, with the recovery path). */
    fun grantAnomalyNotice(reason: String?): String = if (reason == "vk_mismatch") GRANT_VK_MISMATCH_NOTICE else GRANT_ANOMALY_NOTICE

    const val GRANT_ANOMALY_NOTICE: String =
        "A shared-vault invitation could not be verified, so andvari ignored it and changed nothing. Tell your admin — the server may be misbehaving."

    /**
     * TWIN of web Vault.tsx noticeBody's "replay-denied" branch (android SharingScreen +
     * desktop Ui call this directly). Not an error map: the §11 notices are calm statements,
     * and this is the one whose sentence INTERPOLATES (count + vault name) — which is why it
     * stayed hand-written on all three surfaces and drifted three ways (ux-copy--3, polish
     * audit 2026-07-27) while every surface's comment claimed to mirror the others. Wording
     * decisions, recorded so the next editor doesn't re-litigate them:
     *  - "your access", not the natives' "your role": role is the mechanically accurate term
     *    (the member's role likely changed across the grace) but it is jargon to a family
     *    member, and the sibling notice already says "Your access to “X” was removed."
     *  - the reason clause stays (web's half): a notice that only says "couldn't be applied"
     *    invites the reader to suspect data loss — naming the cause IS the reassurance.
     *  - "while the vault was deleted", not web's "while it was deleted" — "it" sat next to
     *    "your access" and could be read as the edit.
     *  - "A recovered edit", not the natives' "1 recovered edit": the article idiom its own
     *    banner neighbour already uses ("An offline change to “X” was refused").
     * [count] is the notice's `parkedCount` with a null taken as 0, and [vaultName] is already
     * resolved by the caller — every §11 notice falls back to "a vault" for a blank name.
     */
    /**
     * Removal proofs v2 (security review 2026-10, root cause A §6.3 step 5; branch A7): a `removed` or `left` whose
     * nonce this device or this account already consumed — a replay of an earlier, genuine removal. Danger tone; the
     * data handling is the same as every removal (kept sealed for 30 days). The notice kind is `replay-denied` with
     * reason [SyncEngine.REMOVAL_REPLAY]. TWIN of web Vault.tsx noticeBody, byte-equal.
     */
    fun removalReplayDeniedNotice(vaultName: String): String =
        "The server says you lost access to “$vaultName”, but it sent a removal notice that was already used once, so andvari did not trust it. " +
            "A sealed copy of its data is kept on this device for 30 days (Sharing → the trash icon). " +
            "If nobody in your household did this, tell your admin — the server may be misbehaving."

    /**
     * Root cause A §8.6 (branch A7), compatibility window only: a `left` that carried no leave proof (an older client
     * left, or the server says so). The calm "You left" plus the one line that lets the human catch a forged one.
     * TWIN of web Vault.tsx noticeBody, byte-equal.
     */
    fun leftUnprovenNotice(vaultName: String): String = "You left “$vaultName”. Didn't do this? Tell your admin."

    /**
     * Sharing review 2026-11 (finding 1): a completed transfer whose proof checks under the vault's key, which every member
     * holds, for an offer this account did not make or had cancelled. The account's ownership record is kept. Warning.
     * TWIN of web Vault.tsx noticeBody, byte-equal.
     */
    fun transferNotOfferedNotice(vaultName: String): String =
        "The server says “$vaultName” has a new owner, from an offer you didn't make or had canceled. Your devices keep their record that you own it. " +
            "If you didn't hand it over, tell your admin — the server, or a member of the vault, may be misbehaving."

    /**
     * A7 review MEDIUM-2: a genuine removal whose nonce another of this user's devices already consumed (it is in
     * account state, not in this device's own set). Calm. TWIN of web Vault.tsx noticeBody, byte-equal.
     */
    fun removalAlreadyRecordedNotice(vaultName: String): String = "Your access to “$vaultName” was removed — already recorded on another of your devices."

    /** A7 review MEDIUM-2, the `left` twin of [removalAlreadyRecordedNotice]. Calm. Byte-equal on web. */
    fun leftAlreadyRecordedNotice(vaultName: String): String = "You left “$vaultName” — already recorded on another of your devices."

    /**
     * A7 review LOW-3: a removal attributed by a v1 proof (in-window only): MAC-verified and single-use, but with no
     * time window, so it is qualified rather than shown as fully genuine. Calm. Byte-equal on web.
     */
    fun removedLegacyNotice(vaultName: String): String = "Your access to “$vaultName” was removed (sent by an older app version)."

    fun replayDeniedNotice(count: Int, vaultName: String): String =
        if (count == 1) {
            "A recovered edit to “$vaultName” couldn't be applied — your access may have changed while the vault was deleted."
        } else {
            "$count recovered edits to “$vaultName” couldn't be applied — your access may have changed while the vault was deleted."
        }

    /**
     * TWIN of web Vault.tsx noticeBody's "write-rejected" LEAD sentence (audit 2026-09-13
     * H03/H19; android SharingScreen + desktop Ui render it verbatim, web appends its own
     * revert tail because only web applies writes optimistically). Fired when the queue drain
     * durably DROPPED rows the server definitively refused — the poison-row class that used to
     * wedge the whole queue. It is deliberately NOT the "write-refused" (permission) sentence:
     * nothing about the member's access changed, the write itself could never apply. The
     * reason clause names the cause, because a bare "couldn't be applied" reads as data loss:
     *  - `unknown_attachment` / `attachment_mismatch` — an attachment the edit referenced no
     *    longer exists on the server (a peer deleted the item, the 24 h orphan sweep, or a
     *    history restore over a since-removed file);
     *  - `item_attachment_quota` / `body_too_large` — too large for the server to accept;
     *  - anything else (a client-minted request the server called malformed) — "the server
     *    refused it", with no false specificity.
     * [count] is the notice's `parkedCount` (null → 0); the article idiom matches its banner
     * neighbours ("An offline change …"); web pins every literal here byte-equal.
     */
    fun writeRejectedNotice(count: Int, vaultName: String, reason: String?): String {
        val lead = if (count == 1) "An offline change to “$vaultName” couldn't be applied" else "$count offline changes to “$vaultName” couldn't be applied"
        val why = when (reason) {
            "unknown_attachment", "attachment_mismatch" ->
                if (count == 1) "an attachment it referenced no longer exists there." else "attachments they referenced no longer exist there."
            "item_attachment_quota", "body_too_large" ->
                if (count == 1) "it was too large for the server to accept." else "they were too large for the server to accept."
            else -> if (count == 1) "the server refused it." else "the server refused them."
        }
        return "$lead — $why"
    }

    // ---- general mapper ----

    /**
     * Map any failure to household copy. An [ApiException] maps by its `code` first
     * (vault-lifecycle rows, `rate_limited`, `bad_totp_code`, `recovery_piece_stale`,
     * `upgrade_required`), then by status class (400/401/403/404/409/410/413/429/5xx);
     * a transport failure ([IOException] — on JVM/Android every `java.io.IOException`,
     * including ktor's connect/socket timeouts) maps to [UNREACHABLE]; anything else to
     * [SOMETHING_WENT_WRONG]. NEVER the exception's own `.message`.
     */
    fun forError(t: Throwable): String = when {
        // H15: a native crypto layer that never loaded is checked FIRST in every ladder — it is
        // permanent and local, so no other row (transport, server, password) may claim it.
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE
        t is KdfPolicyViolationException -> WEAK_KDF_ACTION
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is MemberNotVerifiedException -> MEMBER_NOT_VERIFIED // sharing review 2026-11, item 4
        t is ApiException -> apiCopy(t)
        t is IOException -> UNREACHABLE
        else -> SOMETHING_WENT_WRONG
    }

    // ---- context helpers (specialized fallbacks; ApiException codes still route through
    // the shared map unless the context knows better) ----

    /**
     * Sign-in (email + master password [+ one-time code]) — the native twin of web
     * Welcome.tsx's sign-in catch ladder / extension unlockErrorCopy. [totpTried] widens
     * the 401 sentence to include the one-time code, exactly like web's `totpNeeded`.
     * A non-API, non-transport throw is "Sign-in failed." (web parity): after a 200 login
     * the password is proven, so a late crypto throw must not read as wrong-password. H67's
     * [VaultKeyDamagedException] is the one late throw with a name: it says WHY sign-in stopped
     * instead of inviting a retry that can never succeed.
     */
    fun forSignInError(t: Throwable, totpTried: Boolean = false): String = when {
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE // H15: never "Sign-in failed. Please try again."
        t is KdfPolicyViolationException -> WEAK_KDF_SIGN_IN
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is ApiException -> when {
            t is UpgradeRequiredException || t.code == "upgrade_required" || t.status == 426 -> UPGRADE_REQUIRED
            t.code == "totp_required" -> TOTP_CODE_NEEDED
            t.code == "public_login_requires_totp" -> PUBLIC_LOGIN_REQUIRES_TOTP
            t.status == 401 -> if (totpTried) WRONG_EMAIL_PASSWORD_OR_CODE else WRONG_EMAIL_OR_PASSWORD
            t.code == "rate_limited" || t.status == 429 -> TOO_MANY_REQUESTS
            else -> SIGN_IN_SERVER_PROBLEM
        }
        t is IOException -> UNREACHABLE
        else -> SIGN_IN_FAILED
    }

    /**
     * Unlock (master password against known account keys) — web Welcome.tsx unlock-gate +
     * AutofillUnlockActivity territory. Here (and only here + [forSaveError]'s re-auth
     * path) a plain [CryptoException] IS "wrong master password" — the sole un-wrapped
     * crypto step — EXCEPT the identity-mismatch signal, which never softens, and EXCEPT
     * [VaultKeyDamagedException] (H67), which is not a CryptoException at all precisely so
     * that this row can never claim a structurally unreadable key blob was a typo. The android
     * autofill lane may pre-map IO → [UNLOCK_OFFLINE_NO_KEYS] and 401 →
     * [SESSION_EXPIRED_AUTOFILL] when its context applies, then delegate the rest.
     */
    fun forUnlockError(t: Throwable): String = when {
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE // H15: never "Couldn't unlock — please try again."
        t is KdfPolicyViolationException -> WEAK_KDF_SIGN_IN
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is CryptoException -> WRONG_MASTER_PASSWORD
        t is ApiException -> when {
            t is UpgradeRequiredException || t.code == "upgrade_required" || t.status == 426 -> UPGRADE_REQUIRED
            t.status == 401 -> SESSION_EXPIRED
            t.code == "rate_limited" || t.status == 429 -> TOO_MANY_REQUESTS
            else -> UNLOCK_SERVER_PROBLEM
        }
        t is IOException -> UNREACHABLE
        else -> UNLOCK_FAILED
    }

    /**
     * Save/edit an item (editor save, autofill save-confirm). IO → [SAVE_FAILED_OFFLINE]
     * (H17: a THROWN transport failure means the write was NOT queued — a durable engine
     * returns [SaveOutcome.QUEUED] instead of throwing, and the natives render
     * [SAVE_OFFLINE] on that return, never on this ladder); server refusals route through
     * the shared code map (409/conflict → "changed somewhere else", 401 → session expired,
     * lifecycle rows, H03's `unknown_attachment`/`attachment_mismatch` → the attachment
     * sentence); a crypto throw on the save-time re-auth path is wrong-password; anything
     * else → [SAVE_FAILED].
     */
    fun forSaveError(t: Throwable): String = when {
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE
        t is KdfPolicyViolationException -> WEAK_KDF_ACTION
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is VaultKeyNotVerifiedException -> VAULT_NOT_VERIFIED // A6: a legacy key is read-only, never "wrong password"
        t is ItemChangedVaultsException -> ITEM_CHANGED_VAULTS // A1b INV-EDIT: reopen, never re-target
        t is NoPersonalVaultException -> NO_PERSONAL_VAULT // A9: no default destination, never "wrong master password"
        t is CryptoException -> WRONG_MASTER_PASSWORD
        t is ApiException -> apiCopy(t)
        t is IOException -> SAVE_FAILED_OFFLINE
        else -> SAVE_FAILED
    }

    /**
     * Import, local read/parse phase (file picker bytes → [CsvImport.parse]/plan): the
     * file never left the device, so BOTH an IO failure and an unclassified throw are
     * honestly "couldn't read that file" — never network copy. Recognized
     * [CsvImport.ImportException] codes keep their richer per-surface copy at the call
     * site; the PUSH phase of an import (network) should map with [forError]/[forSyncError].
     */
    fun forImportError(t: Throwable): String = when {
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE
        t is KdfPolicyViolationException -> WEAK_KDF_ACTION
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is ApiException -> apiCopy(t)
        else -> FILE_READ_FAILED
    }

    /**
     * Sync/refresh. IO → [SYNC_OFFLINE] (cached data is still showing — reassure, don't
     * alarm); callers that special-case a silent background poll or the blocking 426
     * screen do so BEFORE delegating, exactly like today.
     */
    fun forSyncError(t: Throwable): String = when {
        t is CryptoUnavailableException -> CRYPTO_UNAVAILABLE
        t is KdfPolicyViolationException -> WEAK_KDF_ACTION
        isIdentityMismatch(t) -> IDENTITY_MISMATCH
        t is VaultKeyDamagedException -> ACCOUNT_KEYS_DAMAGED // H67: never the password, never a retry
        t is ApiException -> apiCopy(t)
        t is IOException -> SYNC_OFFLINE
        else -> SYNC_FAILED
    }

    /**
     * Server-TOTP setup/confirm/disable/status. The TOTP specialization lives in the
     * shared code map's `bad_totp_code` row ([BAD_TOTP_CODE]) — this named seam exists so
     * TOTP call sites bind one stable helper if the wording ever diverges from [forError].
     */
    fun forTotpError(t: Throwable): String = forError(t)

    /**
     * Enrollment (invite → register). Every refusal `Service.register` can throw has a curated
     * row in [apiCopy]'s code map below, so this mapper is thin on purpose: its ONE job is the
     * H1 context — an enroll is a credential ceremony, so a weakened-KDF push reads with the
     * sign-in wording ([WEAK_KDF_SIGN_IN]), not the neutral [WEAK_KDF_ACTION].
     *
     * The register-gate rows are asserted COMPLETE against the server source by
     * `RegisterRefusalCoverageTest` — a new BadRequest in `register` fails that test rather
     * than shipping as "The server couldn't accept that request", which is what android showed
     * for every one of them before F26.
     */
    fun forEnrollError(t: Throwable): String =
        if (t is KdfPolicyViolationException) WEAK_KDF_SIGN_IN else forError(t)

    // ---- internals ----

    /**
     * The shared ApiException code/status map. Named codes first (the ten vault-lifecycle
     * rows are byte-equal to what BOTH natives' friendlyError maps show today — the
     * hand-synced duplication #23 exists to delete), then the status-class ladder.
     * [AndvariApi.errorFrom]'s non-JSON fallback mints code `http_<status>`, so the
     * ladder keys on STATUS — unknown codes still land on honest copy.
     */
    private fun apiCopy(e: ApiException): String = when (e.code) {
        // Vault lifecycle (§11) — NATIVE-PINNED, identical in android + desktop today.
        "owner_must_transfer_or_delete" -> "You own this vault, so you can't just leave it — make someone else the owner first, or delete it."
        "vault_deleted" -> "This vault was deleted. The owner can restore it for a few more days."
        "vault_gone" -> "The restore window has passed — this vault's data has been erased."
        "vault_state_changed" -> "This vault changed since you tried that — reload and try again."
        "transfer_not_pending" -> "This ownership offer is no longer active."
        "not_transfer_target" -> "This ownership offer isn't for you, or it couldn't be verified."
        "stale_meta" -> "This vault changed somewhere else — reload and try the rename again."
        "not_a_member" -> "They have to be a member of this vault first."
        "user_inactive" -> "That account has been disabled — ask your admin to re-enable it first."
        "not_vault_owner" -> "Only the vault's owner can do that."
        // Enrollment / invite (§F.4, every BadRequest `Service.register` throws — audit F26).
        // Promoted byte-equal from web `enrollError` + the desktop enroll sheet wherever those two
        // already agreed, so adopting this table is a zero-copy-diff swap on both. The two that
        // did NOT agree are resolved here, once:
        //  - `invalid_invite` takes desktop's "code" over web's "token" — the field a household
        //    member types into is labelled "Invite code or link" on every client; "token" is the
        //    wire's word for it, not theirs.
        //  - `escrow_not_allowed_when_waived` drops web's "reload and" (a browser-only gesture:
        //    the natives toggle the step in place) and keeps curly quotes, the canon's house style.
        "invalid_invite" -> "That invite code is not valid."
        // Benign double-use dominates (a second family device scanning the same QR) — nudge to
        // Sign in rather than alarming.
        "invite_used" -> "That invite has already been used. Already set up this account? Switch to Sign in."
        "invite_expired" -> "That invite has expired."
        "invite_email_mismatch" -> "This invite was created for a different email address — ask your admin for a new invite."
        "email_taken" -> "An account with that email already exists."
        // §F.4 posture gate. `escrow_required` = the invite wants the admin backstop but this
        // enrollment offered none (the waived posture — where an invite is passed on as a bare
        // token, `enrollPosture` defaults to waived, so this is the DEFAULT-path refusal, not an
        // exotic one). It had no curated row on ANY client: web printed the raw wire code and
        // desktop fell through to the generic 400, because the sentence that fits it was keyed to
        // `recovery_required` — a different condition entirely (see its row below).
        "escrow_required" -> "This invite needs the admin backstop — set up with the recovery-sheet step (you'll need the printed sheet your admin gave you), or ask your admin for a member-only invite."
        "escrow_not_allowed_when_waived" -> "This invite is set to “member-only” (no admin backstop) — set up without the recovery-sheet step, or ask your admin for a new invite."
        // The org has no recovery key configured at all, so no invite of this posture can be
        // completed by anyone. Only the admin can clear it.
        "escrow_not_configured" -> "This server hasn't finished setting up the admin backstop — ask your admin to finish it, or to send you a member-only invite."
        // A tampering signal (the sealed escrow would go to a key the printed sheet doesn't
        // attest) — never softened into retry copy, exactly like [IDENTITY_MISMATCH].
        "escrow_fingerprint_mismatch" -> "Recovery fingerprint mismatch — do not proceed; contact your admin."
        // NOT the posture gate (that is `escrow_required` above): the server refuses because the
        // per-member recovery block was absent or malformed. Every client always sends one, so
        // this is an app fault, never something the user did — say so without blaming them.
        "recovery_required" -> "andvari couldn't finish setting up your recovery phrase — start the setup again, and update andvari if it keeps happening."
        // H03 (audit 2026-09-13): the server's per-mutation `rejected` verdict (spec 03 §5),
        // re-thrown by SyncEngine for the save that sent it. Permanent — the generic 400
        // "try again" row below would repeat identically; the user has to drop the attachment.
        "unknown_attachment", "attachment_mismatch" -> SAVE_REJECTED_ATTACHMENT
        // Named specifics.
        "bad_totp_code" -> BAD_TOTP_CODE
        // First TOTP enrollment's password proof (spec 03 §2, security review 2026-10).
        "reauth_failed" -> "That master password isn't right — try again."
        "reauth_required" -> "Enter your master password to turn on two-factor sign-in."
        "recovery_piece_stale" -> "Your recovery phrase was replaced from another device — set up recovery again from Settings."
        "rate_limited" -> TOO_MANY_REQUESTS
        "upgrade_required" -> UPGRADE_REQUIRED
        else -> when {
            e is UpgradeRequiredException || e.status == 426 -> UPGRADE_REQUIRED
            e.status == 401 -> SESSION_EXPIRED
            e.status == 403 -> "You don't have permission to do that."
            e.status == 404 -> "The server couldn't find that — it may have been removed on another device."
            e.status == 409 -> "That changed somewhere else — sync, then try again."
            e.status == 410 -> "That's no longer available — it may have expired or been removed."
            e.status == 413 -> "The server refused that upload — it may be too large, or storage may be full."
            e.status == 429 -> TOO_MANY_REQUESTS
            e.status >= 500 -> SERVER_PROBLEM
            e.status == 400 -> "The server couldn't accept that request — try again, and update andvari if it keeps happening."
            else -> SOMETHING_WENT_WRONG
        }
    }

    /**
     * The identity-mismatch tampering signal (spec 01 §5): core `Account.unlockFromUvk`
     * throws a [CryptoException] whose message starts with "identity key mismatch" —
     * DISTINCT from the wrong-password AEAD failures on purpose. Same marker check the
     * android autofill unlock uses today; the marker string is pinned by HouseholdCopyTest
     * so a reword in Account.kt cannot silently break this detection.
     */
    private fun isIdentityMismatch(t: Throwable): Boolean =
        t is CryptoException && t.message?.contains("identity key mismatch") == true
}
