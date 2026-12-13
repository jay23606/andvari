// The names the tests of the offline copy's per-account choice take from the product. Only the right-hand side of an
// entry may be replaced, by a call that keeps what the entry says it MEANS; nothing else in this file changes without a
// written security review.
import type { VaultCache } from "../vault/idbcache";
import type { MayWrite } from "../vault/policywipe";
import type { VaultStore } from "../vault/store";
import { gatedCache } from "./opensession";
import { declineCacheNudge, finishOwedWipes, keepCopyWithWaitingChanges, migrateCacheConsentOnce, type OwnCopyTab, setOfflineCopyEnabled, turnOwnOfflineCopyOff } from "./session";

/**
 * S1. [userId] answers the one-time offer of an offline copy with "not on this device" (App's decline of the offer).
 * The answer is that account's own; it must change no other account's choice on this browser.
 */
export async function declineOfferFor(userId: string): Promise<void> {
  declineCacheNudge(userId);
}

/**
 * S2. [userId] turns its own offline copy on (the Settings switch, and the accept of the one-time offer). It must
 * change no other account's choice on this browser.
 */
export async function turnOwnCopyOn(userId: string): Promise<void> {
  await setOfflineCopyEnabled(userId, true);
}

/**
 * What a tab holds of the account whose copy it turns off: its transport (the client's session and binding, read at
 * each request as `senderForCopy` reads them), its wire client, the open store of that tab where it has a vault open
 * (null where none), and the question asked of each change before it is sent (ui/session.ts policyWipeQuestion).
 */
export interface Tab {
  readonly client: { getTokens(): unknown; boundUserId: string | null };
  readonly wire: OwnCopyTab["wire"];
  readonly store: VaultStore | null;
  readonly mayWrite: MayWrite;
}

/** What a turn-off of an account's own copy answers, read as structure, never as words. */
export interface OwnCopyOff {
  /** Whether the copy is gone now. */
  readonly gone: boolean;
  /** The changes the server's own answer says it took during this turn-off (applied, or a duplicate of one it had). */
  readonly sent: number;
  /**
   * The changes waiting in the copy that the server is not known to hold at the end of this turn-off: refused, never
   * sent (no connection, no session), or sent with no answer in time. Null: this browser cannot tell.
   */
  readonly notSent: number | null;
}

/**
 * S3. Settings' "off" for the copy of [userId], asked from [tab]. The changes that wait in the copy are sent ONCE
 * (as the server's policy wipe sends them), then counted. The copy is wiped only when none is left unsent, or when
 * [confirmed] is the count the person was shown and confirmed and it is still the count now (the "will be lost"
 * confirm of the sign-out and of the Settings card). Otherwise nothing is wiped and the account's choice waits. Asked
 * from a tab that does not hold [userId]'s own session it sends nothing and wipes nothing. It may resolve with
 * `gone: false` or reject in that case; the tests read only what happened.
 *
 * Today: the switch wipes at once, whatever waits and whoever asks, and nothing is sent; the placeholder says so.
 */
export async function turnOwnCopyOff(userId: string, tab: Tab, confirmed?: { readonly notSent: number | null }): Promise<OwnCopyOff> {
  const r = await turnOwnOfflineCopyOff(userId, tab, confirmed);
  return { gone: r.gone, sent: r.sent, notSent: r.notSent };
}

/**
 * S4. The opener the vault's own opening uses by default (ui/opensession.ts enterVault's `openCache`, today the
 * module's `gatedCache`): [userId]'s copy where the copy is on for that account here, otherwise a cache that keeps
 * nothing. Replace with that very opener (exported), not with a copy of its rule.
 *
 * Today the placeholder reaches the same gate through `copyAsItIs`, whose first step is the same `copyHere` that
 * `gatedCache` asks, and opens the copy the way `gatedCache` opens a copy that is on.
 */
export async function openCopyAsTheVaultDoes(userId: string): Promise<VaultCache> {
  return gatedCache(userId);
}

/**
 * S5. What a start of the app does about the offline copy before the first opening, with the account the session record
 * names ([userId], null for a signed-out start): today App's first effects, the owed wipes finished and the one-time
 * consent step. Where the reading of an older browser-wide "no" is done at a start, it is done here.
 */
export async function startOfApp(userId: string | null): Promise<void> {
  await finishOwedWipes();
  await migrateCacheConsentOnce(userId);
  await keepCopyWithWaitingChanges(userId);
}
