package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.CryptoUnavailableException
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Pins every [HouseholdCopy] sentence VERBATIM (the extension errors.test.ts idiom, #23):
 * expected values are string literals, never the constants themselves, so an edit to
 * either side is a loud test failure — cross-client copy drift fails here instead of
 * confusing a family member. The web/extension sources of the byte-equal twins are named
 * in HouseholdCopy's KDoc; editing a twin is a deliberate BOTH-sides change.
 */
class HouseholdCopyTest {

    /** Raw wire detail that must never reach a family member's screen. */
    private val leak = "SQLSTATE 23505 duplicate key value violates unique constraint \"items_pkey\""

    private fun api(status: Int, code: String) = ApiException(status, code, leak)

    /** The exact sentence core Account.unlockFromUvk throws (spec 01 §5) — pins the
     *  "identity key mismatch" marker [HouseholdCopy] detects; reword Account.kt and this
     *  fails, pointing at the coupled contains() check. */
    private val identityMismatch = CryptoException(
        "identity key mismatch — the server returned an identity public key that " +
            "your account's sealed seed does not derive; possible server compromise. Do not proceed.",
    )

    private fun weakKdf() = KdfPolicyViolationException("kdf_below_floor", KdfParams())

    // ---- the canon constants, verbatim ----

    @Test
    fun canonConstants_pinnedVerbatim() {
        // TWIN: web/src/ui/errors.ts UNREACHABLE + extension/src/errors.ts UNREACHABLE
        // (em dash U+2014, ASCII apostrophes).
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.UNREACHABLE)
        assertEquals("Something went wrong — please try again.", HouseholdCopy.SOMETHING_WENT_WRONG)
        // TWIN: web Recover.tsx verify/reset ApiError branch.
        assertEquals("The server had a problem answering — try again in a moment.", HouseholdCopy.SERVER_PROBLEM)
        // TWIN: web Welcome.tsx unlock-gate 401.
        assertEquals("Session expired — sign in again.", HouseholdCopy.SESSION_EXPIRED)
        // NATIVE-PINNED: android autofill activities (rendered inside another app).
        assertEquals("Session expired — open andvari and sign in again.", HouseholdCopy.SESSION_EXPIRED_AUTOFILL)
        // NATIVE-PINNED: both natives' friendlyError 429 row.
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.TOO_MANY_REQUESTS)
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.UPGRADE_REQUIRED)
        // TWIN: web account.ts IdentityMismatchError + extension "identity_mismatch".
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.IDENTITY_MISMATCH)
        // TWIN: web/src/vault/account.ts VAULT_KEYS_DAMAGED + extension unlockErrorCopy("keys_damaged")
        // (audit H67 — ASCII apostrophe in "account's", no em dash).
        assertEquals("This account's stored keys are damaged or from a newer version, so sign-in cannot continue. Contact your admin or restore from a backup.", HouseholdCopy.ACCOUNT_KEYS_DAMAGED)
        // TWIN: web crypto/keys.ts WEAK_KDF_MESSAGE (H1, spec 05 T1).
        assertEquals("This server sent weakened security settings for your master password. The action was blocked to protect you — contact your admin.", HouseholdCopy.WEAK_KDF_ACTION)
        // TWIN (H122): extension/src/errors.ts weakened-KDF row + both natives' H1 sentence — all
        // three canons end "contact your admin." now; "administrator" on any side is drift.
        assertEquals("This server sent weakened security settings for your master password. Sign-in was blocked to protect you — contact your admin.", HouseholdCopy.WEAK_KDF_SIGN_IN)
        // NATIVE-ONLY (H15): the libsodium binding did not load — permanent, local, not the password.
        assertEquals("andvari couldn't start its encryption library on this device, so it can't sign in — this is not a password problem, and trying again won't help. Reinstall andvari; if it keeps happening, tell whoever set up your server.", HouseholdCopy.CRYPTO_UNAVAILABLE)
        // TWIN: web Welcome.tsx unlock-gate terminal.
        assertEquals("Wrong master password.", HouseholdCopy.WRONG_MASTER_PASSWORD)
        // TWIN: web Welcome.tsx sign-in 401 + extension "bad_credentials".
        assertEquals("Wrong email or master password.", HouseholdCopy.WRONG_EMAIL_OR_PASSWORD)
        // TWIN: web Welcome.tsx sign-in 401 with a one-time code in play.
        assertEquals("Wrong email, master password, or one-time code.", HouseholdCopy.WRONG_EMAIL_PASSWORD_OR_CODE)
        // TWIN: web Welcome.tsx sign-in terminal + extension "unknown".
        assertEquals("Sign-in failed. Please try again.", HouseholdCopy.SIGN_IN_FAILED)
        // TWIN: web Welcome.tsx sign-in ApiError branch + extension "server_error".
        assertEquals("The server had a problem answering — your details may be fine. Try again in a moment.", HouseholdCopy.SIGN_IN_SERVER_PROBLEM)
        // TWIN: web Welcome.tsx unlock-gate ApiError branch ("password", not "details").
        assertEquals("The server had a problem answering — your password may be fine. Try again in a moment.", HouseholdCopy.UNLOCK_SERVER_PROBLEM)
        assertEquals("Couldn't unlock — please try again.", HouseholdCopy.UNLOCK_FAILED)
        // TWIN: web Welcome.tsx "public_login_requires_totp" (spec 03 §2).
        assertEquals("This account doesn't have two-factor sign-in turned on, and this address only accepts accounts that do. Connect from inside (VPN/LAN), turn it on in Settings, then retry.", HouseholdCopy.PUBLIC_LOGIN_REQUIRES_TOTP)
        assertEquals("This account needs a one-time code — enter the code from your authenticator app.", HouseholdCopy.TOTP_CODE_NEEDED)
        // NATIVE-PINNED: desktop totpOp wording (deliberately unifies android's variant).
        assertEquals("That code isn't right — check your authenticator and try again.", HouseholdCopy.BAD_TOTP_CODE)
        // NATIVE-PINNED: SaveConfirmActivity's IOException sentence. G23: the save is durably
        // queued — the copy must not claim failure or invite a duplicating re-save.
        assertEquals("Offline — your save is queued and will finish when you're connected.", HouseholdCopy.SAVE_OFFLINE)
        // TWIN: extension saveErrorCopy("failed").
        assertEquals("Could not save — try again.", HouseholdCopy.SAVE_FAILED)
        // NATIVE-PINNED: desktop manual-refresh offline notice.
        assertEquals("Can't reach the server right now — showing what's synced on this device.", HouseholdCopy.SYNC_OFFLINE)
        assertEquals("Sync didn't finish — please try again.", HouseholdCopy.SYNC_FAILED)
        assertEquals("Couldn't read that file — try choosing it again.", HouseholdCopy.FILE_READ_FAILED)
        // NATIVE-PINNED: AutofillUnlockActivity's offline-no-cache sentence.
        assertEquals("Offline, and no saved keys — open andvari once while online.", HouseholdCopy.UNLOCK_OFFLINE_NO_KEYS)
        // ANDROID-ONLY (F27): the platform's cleartext refusal, never dressed up as UNREACHABLE.
        assertEquals("Android blocks unencrypted http:// connections to other devices — put your server behind https (a reverse proxy, or Tailscale Serve), then try again.", HouseholdCopy.CLEARTEXT_BLOCKED)
        // TWIN (F04): web Vault.tsx Trash header + delete confirm, android TrashScreen, desktop
        // TrashScreen. One sentence on all three; a client that reworded it drifts loudly here.
        assertEquals("Restoring an item brings its attached files back too.", HouseholdCopy.TRASH_RESTORE_NO_ATTACHMENTS)
    }

    // ---- enrollment / invite refusals (audit F26) ----

    /**
     * The register-gate table, promoted out of web `enrollError` + the desktop enroll sheet into
     * the ONE code map (android had no table at all and rendered "The server couldn't accept that
     * request — try again, and update andvari if it keeps happening." for every row below: false
     * twice over, and the same member on web was unblocked in one tap).
     *
     * Verbatim literals, the file's house idiom — these are the sentences web's `enrollError`
     * switch must now render, so a reword on either side fails here rather than splitting the
     * fleet again. `RegisterRefusalCoverageTest` separately asserts this table is COMPLETE
     * against the server source.
     */
    @Test
    fun enrollmentRefusals_pinnedVerbatim() {
        assertEquals("That invite code is not valid.", HouseholdCopy.forEnrollError(api(400, "invalid_invite")))
        assertEquals("That invite has already been used. Already set up this account? Switch to Sign in.", HouseholdCopy.forEnrollError(api(400, "invite_used")))
        assertEquals("That invite has expired.", HouseholdCopy.forEnrollError(api(400, "invite_expired")))
        assertEquals("This invite was created for a different email address — ask your admin for a new invite.", HouseholdCopy.forEnrollError(api(400, "invite_email_mismatch")))
        assertEquals("An account with that email already exists.", HouseholdCopy.forEnrollError(api(400, "email_taken")))
        // The row that existed NOWHERE: web printed "Enrollment failed (escrow_required)." and
        // desktop fell through to the generic 400, because the sentence was keyed to a different
        // condition (`recovery_required`, below). Reachable on the DEFAULT path.
        assertEquals("This invite needs the admin backstop — set up with the recovery-sheet step (you'll need the printed sheet your admin gave you), or ask your admin for a member-only invite.", HouseholdCopy.forEnrollError(api(400, "escrow_required")))
        assertEquals("This invite is set to “member-only” (no admin backstop) — set up without the recovery-sheet step, or ask your admin for a new invite.", HouseholdCopy.forEnrollError(api(400, "escrow_not_allowed_when_waived")))
        assertEquals("This server hasn't finished setting up the admin backstop — ask your admin to finish it, or to send you a member-only invite.", HouseholdCopy.forEnrollError(api(400, "escrow_not_configured")))
        assertEquals("Recovery fingerprint mismatch — do not proceed; contact your admin.", HouseholdCopy.forEnrollError(api(400, "escrow_fingerprint_mismatch")))
        // NOT the posture gate: the client's member-recovery block was absent/malformed. Never
        // the admin-backstop sentence — that mis-keying is the bug this table fixes.
        assertEquals("andvari couldn't finish setting up your recovery phrase — start the setup again, and update andvari if it keeps happening.", HouseholdCopy.forEnrollError(api(400, "recovery_required")))
        assertFalse(HouseholdCopy.forEnrollError(api(400, "recovery_required")).contains("admin backstop"))
    }

    @Test
    fun enrollLadder_isTheGeneralMapPlusTheSignInContextForH1() {
        // An enroll IS a credential ceremony — H1 reads with the sign-in wording, not the neutral one.
        assertEquals("This server sent weakened security settings for your master password. Sign-in was blocked to protect you — contact your admin.", HouseholdCopy.forEnrollError(weakKdf()))
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.forEnrollError(identityMismatch))
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.forEnrollError(IOException("no route")))
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forEnrollError(api(429, "rate_limited")))
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forEnrollError(UpgradeRequiredException("upgrade_required", leak)))
        // An unrecognized refusal still lands on honest generic copy, never the raw message.
        assertEquals("The server couldn't accept that request — try again, and update andvari if it keeps happening.", HouseholdCopy.forEnrollError(api(400, "some_future_code")))
    }

    // ---- lifecycle-notice copy (spec 03 §11) ----

    /**
     * ux-copy--3 (polish audit 2026-07-27): the replay-denied notice was hand-written on web,
     * android and desktop and had forked three ways (clause order, "access" vs "role", "A
     * recovered edit" vs "1 recovered edit"). Same verbatim idiom as the constants above, plus
     * both count branches — and web's byte-equal templates are pinned to THIS file's literals by
     * web/src/ui/vault-copy.test.ts, so a reword must land on every surface at once.
     */
    @Test
    fun replayDeniedNotice_pinnedVerbatim_bothCountBranches() {
        // Curly quotes U+201C/U+201D around the name (all §11 notices), em dash U+2014, ASCII
        // apostrophe in "couldn't" (the canon's house style).
        assertEquals(
            "A recovered edit to “Household” couldn't be applied — your access may have changed while the vault was deleted.",
            HouseholdCopy.replayDeniedNotice(1, "Household"),
        )
        assertEquals(
            "3 recovered edits to “Household” couldn't be applied — your access may have changed while the vault was deleted.",
            HouseholdCopy.replayDeniedNotice(3, "Household"),
        )
        // 0 is reachable (a null parkedCount is taken as 0 by every caller) and must stay plural.
        assertEquals(
            "0 recovered edits to “Household” couldn't be applied — your access may have changed while the vault was deleted.",
            HouseholdCopy.replayDeniedNotice(0, "Household"),
        )
        // The caller resolves a blank name to "a vault" (§11 house rule) — the canon just renders it.
        assertEquals(
            "A recovered edit to “a vault” couldn't be applied — your access may have changed while the vault was deleted.",
            HouseholdCopy.replayDeniedNotice(1, "a vault"),
        )
        // The retired wordings must not creep back on any surface (see the KDoc's decision notes).
        assertFalse(HouseholdCopy.replayDeniedNotice(2, "Household").contains("your role"))
    }

    /** Root cause A §3.1: the key-precedence notices, pinned verbatim (web pins its twins to this source). */
    @Test
    fun keyPrecedenceNotices_pinnedVerbatim() {
        assertEquals(
            "The server sent a key for “Household” that doesn't match the one saved for your account. andvari kept your own key and ignored the other. Tell your admin — the server may be misbehaving.",
            HouseholdCopy.vkMismatchNotice("Household"),
        )
        assertTrue(HouseholdCopy.KEY_UNREADABLE_NOTICE.startsWith("The key for one of your vaults is unreadable — tell your admin."))
    }

    // ---- forError: the shared map ----

    @Test
    fun forError_vaultLifecycleCodes_renderTheNativeFriendlyErrorRows() {
        // Byte-equal to BOTH natives' friendlyError maps today (§11) — the duplication #23 retires.
        assertEquals("You own this vault, so you can't just leave it — make someone else the owner first, or delete it.", HouseholdCopy.forError(api(409, "owner_must_transfer_or_delete")))
        assertEquals("This vault was deleted. The owner can restore it for a few more days.", HouseholdCopy.forError(api(410, "vault_deleted")))
        assertEquals("The restore window has passed — this vault's data has been erased.", HouseholdCopy.forError(api(410, "vault_gone")))
        assertEquals("This vault changed since you tried that — reload and try again.", HouseholdCopy.forError(api(409, "vault_state_changed")))
        assertEquals("This ownership offer is no longer active.", HouseholdCopy.forError(api(409, "transfer_not_pending")))
        assertEquals("This ownership offer isn't for you, or it couldn't be verified.", HouseholdCopy.forError(api(403, "not_transfer_target")))
        assertEquals("This vault changed somewhere else — reload and try the rename again.", HouseholdCopy.forError(api(409, "stale_meta")))
        assertEquals("They have to be a member of this vault first.", HouseholdCopy.forError(api(400, "not_a_member")))
        assertEquals("That account has been disabled — ask your admin to re-enable it first.", HouseholdCopy.forError(api(403, "user_inactive")))
        assertEquals("Only the vault's owner can do that.", HouseholdCopy.forError(api(403, "not_vault_owner")))
    }

    @Test
    fun forError_namedCodes() {
        assertEquals("That code isn't right — check your authenticator and try again.", HouseholdCopy.forError(api(400, "bad_totp_code")))
        assertEquals("Your recovery phrase was replaced from another device — set up recovery again from Settings.", HouseholdCopy.forError(api(409, "recovery_piece_stale")))
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forError(api(429, "rate_limited")))
        // The code is the contract (errorFrom rule) — and the typed subclass maps the same.
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forError(api(426, "upgrade_required")))
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forError(UpgradeRequiredException("upgrade_required", leak)))
    }

    @Test
    fun forError_statusLadder_unknownCodesStillLandOnHonestCopy() {
        // errorFrom's non-JSON fallback mints code "http_<status>" — the ladder keys on status.
        assertEquals("The server couldn't accept that request — try again, and update andvari if it keeps happening.", HouseholdCopy.forError(api(400, "http_400")))
        assertEquals("Session expired — sign in again.", HouseholdCopy.forError(api(401, "unauthorized")))
        assertEquals("You don't have permission to do that.", HouseholdCopy.forError(api(403, "no_grant")))
        assertEquals("The server couldn't find that — it may have been removed on another device.", HouseholdCopy.forError(api(404, "not_found")))
        assertEquals("That changed somewhere else — sync, then try again.", HouseholdCopy.forError(api(409, "conflict")))
        assertEquals("That's no longer available — it may have expired or been removed.", HouseholdCopy.forError(api(410, "resync_required")))
        assertEquals("The server refused that upload — it may be too large, or storage may be full.", HouseholdCopy.forError(api(413, "attachment_too_large")))
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forError(api(429, "http_429")))
        assertEquals("The server had a problem answering — try again in a moment.", HouseholdCopy.forError(api(500, "internal")))
        assertEquals("The server had a problem answering — try again in a moment.", HouseholdCopy.forError(api(502, "http_502")))
        // No named code, no recognized status — the neutral terminal, never the raw message.
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forError(api(418, "im_a_teapot")))
    }

    @Test
    fun forError_transportSecurityAndUnknownTypes() {
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.forError(IOException("connect timed out")))
        assertEquals("This server sent weakened security settings for your master password. The action was blocked to protect you — contact your admin.", HouseholdCopy.forError(weakKdf()))
        // The tampering signal NEVER softens — and never echoes the long core message.
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.forError(identityMismatch))
        // A plain crypto failure in a GENERIC context is not attributable to the password.
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forError(CryptoException("aead open failed")))
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forError(RuntimeException("raw leak")))
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forError(IllegalStateException()))
    }

    // ---- the #23 guarantee: raw text never surfaces, from ANY mapper ----

    @Test
    fun noMapper_everReturnsTheRawMessage() {
        val throwables = listOf<Throwable>(
            api(400, "weird_new_code"), api(401, "unauthorized"), api(409, "conflict"),
            api(500, "internal"), api(418, "im_a_teapot"),
            UpgradeRequiredException("upgrade_required", leak),
            IOException("raw leak"), RuntimeException("raw leak"), CryptoException("raw leak"),
            // H15: its own message embeds the loader's — "raw leak" here — and must not surface.
            CryptoUnavailableException(IllegalStateException("raw leak")),
            // H67: its message embeds the structural reason ("raw leak" here) — copy must not.
            VaultKeyDamagedException("raw leak"),
        )
        val mappers = listOf<(Throwable) -> String>(
            HouseholdCopy::forError,
            { HouseholdCopy.forSignInError(it) },
            { HouseholdCopy.forSignInError(it, totpTried = true) },
            HouseholdCopy::forUnlockError,
            HouseholdCopy::forSaveError,
            HouseholdCopy::forImportError,
            HouseholdCopy::forSyncError,
            HouseholdCopy::forTotpError,
            HouseholdCopy::forEnrollError,
        )
        for (t in throwables) for (map in mappers) {
            val copy = map(t)
            assertFalse(copy.contains("SQLSTATE"), "leaked server message for $t: $copy")
            assertFalse(copy.contains("raw leak"), "leaked exception message for $t: $copy")
            assertFalse(copy.contains("im_a_teapot"), "leaked wire code for $t: $copy")
        }
    }

    @Test
    fun forError_genericRuntimeException_returnsTheNeutralSentence_notItsMessage() {
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forError(RuntimeException("raw leak")))
    }

    // ---- sign-in ladder (web Welcome.tsx / extension unlockErrorCopy parity) ----

    @Test
    fun signInLadder_rendersWebsExactCopy() {
        assertEquals("This server sent weakened security settings for your master password. Sign-in was blocked to protect you — contact your admin.", HouseholdCopy.forSignInError(weakKdf()))
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.forSignInError(identityMismatch))
        assertEquals("Wrong email or master password.", HouseholdCopy.forSignInError(api(401, "unauthorized")))
        assertEquals("Wrong email, master password, or one-time code.", HouseholdCopy.forSignInError(api(401, "unauthorized"), totpTried = true))
        assertEquals("This account needs a one-time code — enter the code from your authenticator app.", HouseholdCopy.forSignInError(api(401, "totp_required")))
        assertEquals("This account doesn't have two-factor sign-in turned on, and this address only accepts accounts that do. Connect from inside (VPN/LAN), turn it on in Settings, then retry.", HouseholdCopy.forSignInError(api(403, "public_login_requires_totp")))
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forSignInError(UpgradeRequiredException("upgrade_required", leak)))
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forSignInError(api(429, "rate_limited")))
        // A refusal that isn't about the credentials — the server answered; details may be fine.
        assertEquals("The server had a problem answering — your details may be fine. Try again in a moment.", HouseholdCopy.forSignInError(api(500, "internal")))
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.forSignInError(IOException("no route")))
        // Post-login the password is PROVEN — a late throw is never "wrong password" (web parity).
        assertEquals("Sign-in failed. Please try again.", HouseholdCopy.forSignInError(CryptoException("aead open failed")))
        assertEquals("Sign-in failed. Please try again.", HouseholdCopy.forSignInError(RuntimeException("raw leak")))
    }

    // ---- unlock ladder (web unlock-gate / AutofillUnlockActivity parity) ----

    @Test
    fun unlockLadder_cryptoIsWrongPassword_butTamperingNeverSoftens() {
        assertEquals("Wrong master password.", HouseholdCopy.forUnlockError(CryptoException("aead open failed")))
        // The crown rule: the identity-mismatch CryptoException must NOT read as wrong-password.
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.forUnlockError(identityMismatch))
        assertEquals("This server sent weakened security settings for your master password. Sign-in was blocked to protect you — contact your admin.", HouseholdCopy.forUnlockError(weakKdf()))
        assertEquals("Session expired — sign in again.", HouseholdCopy.forUnlockError(api(401, "unauthorized")))
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forUnlockError(api(429, "rate_limited")))
        assertEquals("The server had a problem answering — your password may be fine. Try again in a moment.", HouseholdCopy.forUnlockError(api(500, "internal")))
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forUnlockError(UpgradeRequiredException("upgrade_required", leak)))
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.forUnlockError(IOException("offline")))
        // Unknown Throwable: never blame the password for an arbitrary failure (unlike web,
        // whose unlock structure guarantees only crypto reaches its terminal).
        assertEquals("Couldn't unlock — please try again.", HouseholdCopy.forUnlockError(RuntimeException("raw leak")))
    }

    // ---- the account's stored key blob is unreadable (audit H67) ----

    /**
     * H67: a `wrappedUvk` that is not a well-formed envelope — undecodable base64url, too short,
     * or an envelope version/alg this build does not know — was refused BEFORE the password's wrap
     * key was applied, and then reported as "Wrong email or master password." on every client.
     * No password could have made those checks pass, so that verdict is a lie with teeth: the
     * member resets a working password, then burns their recovery secret when the reset does not
     * help. Every ladder must say the honest, TERMINAL sentence instead — and, crucially, a wrong
     * password must still say the password sentence (the split is the whole fix).
     */
    @Test
    fun damagedAccountKeys_areNeverThePasswordAndNeverARetry() {
        val t = VaultKeyDamagedException("wrappedUvk: unknown envelope version 2")
        val expected = "This account's stored keys are damaged or from a newer version, so sign-in cannot continue. Contact your admin or restore from a backup."
        assertEquals(expected, HouseholdCopy.forSignInError(t))
        assertEquals(expected, HouseholdCopy.forSignInError(t, totpTried = true))
        assertEquals(expected, HouseholdCopy.forUnlockError(t))
        assertEquals(expected, HouseholdCopy.forEnrollError(t))
        assertEquals(expected, HouseholdCopy.forError(t))
        assertEquals(expected, HouseholdCopy.forSaveError(t))
        assertEquals(expected, HouseholdCopy.forImportError(t))
        assertEquals(expected, HouseholdCopy.forSyncError(t))
        assertEquals(expected, HouseholdCopy.forTotpError(t))
        // The collapsed verdicts, by name — reverting the exception split brings these back.
        assertFalse(expected == "Wrong email or master password.")
        assertEquals("Wrong email or master password.", HouseholdCopy.forSignInError(api(401, "unauthorized")))
        assertEquals("Wrong master password.", HouseholdCopy.forUnlockError(CryptoException("aead open failed")))
    }

    // ---- native crypto did not load (audit H15) ----

    /**
     * The desktop's 0.26.3 startup self-check detected "native libsodium did not load" and the
     * sign-in/unlock ladders STILL said "Sign-in failed. Please try again." / "Couldn't unlock —
     * please try again." — a permanent, local failure rendered as the user's fault (H15). The
     * JVM/Android createCryptoProvider() actuals now throw the one typed
     * [CryptoUnavailableException]; every ladder must map it to the honest sentence, ahead of
     * every other row, and never to a retry or wrong-password line.
     */
    @Test
    fun cryptoUnavailable_isTheHonestSentenceOnEveryLadder_neverTryAgainOrWrongPassword() {
        val t = CryptoUnavailableException(IllegalStateException("java.lang.UnsatisfiedLinkError: raw leak"))
        val expected = "andvari couldn't start its encryption library on this device, so it can't sign in — this is not a password problem, and trying again won't help. Reinstall andvari; if it keeps happening, tell whoever set up your server."
        assertEquals(expected, HouseholdCopy.forSignInError(t))
        assertEquals(expected, HouseholdCopy.forSignInError(t, totpTried = true))
        assertEquals(expected, HouseholdCopy.forUnlockError(t))
        assertEquals(expected, HouseholdCopy.forEnrollError(t))
        assertEquals(expected, HouseholdCopy.forError(t))
        assertEquals(expected, HouseholdCopy.forSaveError(t))
        assertEquals(expected, HouseholdCopy.forImportError(t))
        assertEquals(expected, HouseholdCopy.forSyncError(t))
        assertEquals(expected, HouseholdCopy.forTotpError(t))
        // The two retired outcomes, by name.
        assertFalse(expected.contains("Please try again"))
        assertFalse(expected.contains("Wrong master password"))
        // Not a CryptoException on purpose: the unlock ladder reads a bare one as wrong-password.
        assertFalse(CryptoException::class.isInstance(t))
    }

    // ---- save / import / sync / totp specializations ----

    @Test
    fun saveLadder() {
        // H17 (audit 2026-09-13): a THROWN transport failure means the write was NOT queued —
        // a durable engine returns SaveOutcome.QUEUED instead of throwing, and only that return
        // renders SAVE_OFFLINE. This row used to pin the queued sentence unconditionally, which
        // was the false safety claim on every InMemoryVaultCache client.
        assertEquals("Offline — this couldn't be saved. Try again when you're connected.", HouseholdCopy.forSaveError(IOException("socket closed")))
        assertEquals(HouseholdCopy.SAVE_FAILED_OFFLINE, HouseholdCopy.forSaveError(IOException("socket closed")))
        assertFalse(HouseholdCopy.forSaveError(IOException("socket closed")).contains("queued"), "a throw never promises a queue")
        // H03: the server's per-row `rejected` reasons — permanent, never "try again".
        assertEquals("The server refused this save — an attachment it references is no longer there. Remove that attachment, then save again.", HouseholdCopy.forSaveError(api(400, "unknown_attachment")))
        assertEquals(HouseholdCopy.SAVE_REJECTED_ATTACHMENT, HouseholdCopy.forSaveError(api(400, "attachment_mismatch")))
        assertFalse(HouseholdCopy.forSaveError(api(400, "unknown_attachment")).contains("try again,"), "not the generic 400 row")
        assertEquals("Wrong master password.", HouseholdCopy.forSaveError(CryptoException("aead open failed")))
        assertEquals("Server identity key mismatch — possible tampering. Do not proceed; contact your admin.", HouseholdCopy.forSaveError(identityMismatch))
        // Server refusals route through the shared map — 401, conflict, lifecycle rows.
        assertEquals("Session expired — sign in again.", HouseholdCopy.forSaveError(api(401, "unauthorized")))
        assertEquals("That changed somewhere else — sync, then try again.", HouseholdCopy.forSaveError(api(409, "conflict")))
        assertEquals("This vault was deleted. The owner can restore it for a few more days.", HouseholdCopy.forSaveError(api(410, "vault_deleted")))
        assertEquals("Could not save — try again.", HouseholdCopy.forSaveError(RuntimeException("raw leak")))
    }

    /** H03/H19: the "write-rejected" lead — verbatim, both counts, every reason clause. Web
     *  pins the same literals byte-equal (vault-copy.test.ts); the natives render this call. */
    @Test
    fun writeRejectedNotice_namesTheCause_neverPermission() {
        assertEquals("An offline change to “Family” couldn't be applied — an attachment it referenced no longer exists there.", HouseholdCopy.writeRejectedNotice(1, "Family", "unknown_attachment"))
        assertEquals("An offline change to “Family” couldn't be applied — an attachment it referenced no longer exists there.", HouseholdCopy.writeRejectedNotice(1, "Family", "attachment_mismatch"))
        assertEquals("3 offline changes to “Family” couldn't be applied — attachments they referenced no longer exist there.", HouseholdCopy.writeRejectedNotice(3, "Family", "unknown_attachment"))
        assertEquals("An offline change to “Family” couldn't be applied — it was too large for the server to accept.", HouseholdCopy.writeRejectedNotice(1, "Family", "body_too_large"))
        assertEquals("2 offline changes to “Family” couldn't be applied — they were too large for the server to accept.", HouseholdCopy.writeRejectedNotice(2, "Family", "item_attachment_quota"))
        assertEquals("An offline change to “Family” couldn't be applied — the server refused it.", HouseholdCopy.writeRejectedNotice(1, "Family", "bad_request"))
        assertEquals("2 offline changes to “Family” couldn't be applied — the server refused them.", HouseholdCopy.writeRejectedNotice(2, "Family", null))
        assertFalse(HouseholdCopy.writeRejectedNotice(1, "Family", "unknown_attachment").contains("permission"), "not the write-refused (permission) sentence")
    }

    @Test
    fun importLadder_localReadPhase_neverTalksAboutTheNetwork() {
        // The bytes are LOCAL — an IO failure here is a file problem, not a VPN problem.
        assertEquals("Couldn't read that file — try choosing it again.", HouseholdCopy.forImportError(IOException("stream closed")))
        assertEquals("Couldn't read that file — try choosing it again.", HouseholdCopy.forImportError(RuntimeException("charset boom")))
        // An ApiException reaching import still gets honest server copy, not file copy.
        assertEquals("Too many requests — please wait a bit and try again.", HouseholdCopy.forImportError(api(429, "rate_limited")))
    }

    @Test
    fun syncLadder_offlineReassuresAboutCachedData() {
        assertEquals("Can't reach the server right now — showing what's synced on this device.", HouseholdCopy.forSyncError(IOException("unreachable")))
        assertEquals("This andvari server requires a newer version of the app — update andvari, then try again.", HouseholdCopy.forSyncError(UpgradeRequiredException("upgrade_required", leak)))
        assertEquals("Session expired — sign in again.", HouseholdCopy.forSyncError(api(401, "unauthorized")))
        assertEquals("Sync didn't finish — please try again.", HouseholdCopy.forSyncError(RuntimeException("raw leak")))
    }

    @Test
    fun totpLadder_delegatesToTheSharedMap() {
        assertEquals("That code isn't right — check your authenticator and try again.", HouseholdCopy.forTotpError(api(400, "bad_totp_code")))
        assertEquals("Can't reach the andvari server — check your connection (and your VPN, if your server is private), then try again.", HouseholdCopy.forTotpError(IOException("offline")))
        assertEquals("Something went wrong — please try again.", HouseholdCopy.forTotpError(RuntimeException("raw leak")))
    }
}
