/*
 * THE TEST SEAM of the passkey relay tests (pkx-*.test.ts): the ONE file that names what the change adds before it
 * exists. The relay today answers every request "not mine"; these entries name the parts the switched-on relay adds.
 *
 * Every entry marked PLACEHOLDER compiles against today's code and does NOT do what it says it means. Whoever builds
 * the change replaces the RIGHT-HAND SIDE of an entry with one call that keeps what the entry says it MEANS (a field
 * for field mapping of names is part of that one call), and changes nothing else, in this file or any other. A real
 * shape that cannot keep that meaning is a question for a written review (old -> new), not an edit.
 *
 * Rules for the mapping below (they are part of the tests):
 * - Nothing here decides an outcome: no entry filters, cleans, checks, refuses, retries or repairs anything. Each entry
 *   reads what the worker holds or hands on, or passes the person's answer through, unchanged.
 * - Every value an entry hands the tests is read from what the worker itself made (the call it made to its prompt, the
 *   record it keeps, the answer it sent), never from the page and never written here.
 * - usePrompt reaches the worker only through its prompt call; leftBy fires only browser events (the worker's chrome
 *   listeners, the page's own abort), never a function of the worker's module.
 *
 * This file runs under Node's type stripping: no enums, no parameter properties, no namespaces.
 */
import type { PkxRig, PageFrame } from "./pkxrig.ts";

/**
 * What andvari's own prompt is handed for one request: the one prompt call, read field for field from the call the
 * worker makes.
 * - site: the site the prompt names, the host of the browser-set sender origin of the frame that asked (core's host
 *   form), never the page's rpId.
 * - rpId: the relying party id the request is for, once checked against that origin.
 * - kind: "create" for navigator.credentials.create, "signIn" for navigator.credentials.get.
 * - accountName: at create, the site's user name exactly as the worker hands it to the prompt to draw; null at sign-in.
 * - candidates: at sign-in, one entry per passkey of the personal vault the prompt offers, with the stored user name
 *   exactly as the worker hands it to the prompt to draw, and ref, the worker's own token for that passkey; [] at create
 *   and on a locked call.
 * - excluded: at create, true when the prompt tells the person that andvari already has a passkey for this account on
 *   the site (the request's exclude list names one), false otherwise; false at sign-in and on a locked call.
 * - verify: true when the prompt asks the person for the master password for this request, which the worker checks
 *   through the counted check of the ask before showing (askagain.ts): whenever the site requires or prefers user
 *   verification or names no preference (WebAuthn's default is "preferred"), whatever opened andvari before this
 *   request (the master password, a quick unlock) and whatever that ask allows (its grace, its setting). false when
 *   the site discourages it, on a locked call, and on the request's own call after the person unlocked andvari with
 *   the master password in this prompt (see unlocked below).
 * - locked: true when andvari is locked as the worker makes the call (it makes it only once its load says so): the
 *   prompt unlocks andvari in place and answers unlocked. Nothing of the vault is known yet, so candidates is [],
 *   excluded false and verify false, and nothing is made or signed on a locked call's answer. false on every other
 *   call, the request's own call after the unlock included.
 */
export type PromptCall = {
  site: string;
  rpId: string;
  kind: "create" | "signIn";
  accountName: string | null;
  candidates: { ref: unknown; accountName: string }[];
  excluded: boolean;
  verify: boolean;
  locked: boolean;
};

/**
 * What the prompt answers:
 * - allow: with the chosen candidate's ref at sign-in, null at create. masterPassword: what the person typed in the
 *   prompt for this request, given exactly when the call's verify is true (the prompt allows only with it). The worker
 *   checks it through the counted check: the right one makes the allow the consent, and the credential the site gets
 *   then says the person was verified (the UV flag); a wrong one is counted as that check counts it (per account in
 *   this browser, the fifth locks andvari), gives the site nothing, and the worker asks again in the same window: a
 *   new call for the same request, with the same fields, until the right one, a deny, a timeout or that lock (the
 *   site is then refused). Never consent on a locked call.
 * - unlocked: only to a locked call: the person unlocked andvari in this prompt. The worker believes the vault, never
 *   the answer: a vault still locked reads as timeout. With the vault open, the worker makes the request's own call in
 *   the same window, or none (a sign-in no passkey fits then goes to the browser's own function). An unlock with the
 *   master password in this prompt is this request's verification, and only this request's: where the site requires
 *   or prefers verification or names no preference, the request's own call asks for no master password (verify
 *   false), and the credential of its allow says the person was verified (UV). A quick unlock is not: that call asks
 *   for the master password (verify true). The worker reads how andvari was opened from the vault, never from the
 *   answer.
 * - deny: the person said no; the request goes on to the browser's own function, as the page made it.
 * - timeout: the prompt ended with no answer (its own time ran out or its window was closed); the site is refused.
 */
export type PromptAnswer =
  | { kind: "allow"; choice: unknown; masterPassword?: string }
  | { kind: "unlocked" }
  | { kind: "deny" }
  | { kind: "timeout" };

/** The tests' stand-in for andvari's prompt window. */
export type TestPrompt = (call: PromptCall) => Promise<PromptAnswer>;

/**
 * PLACEHOLDER. From now on, in the worker life the rig runs now, every call the worker makes to andvari's own prompt
 * goes to `prompt` in place of the window, once per call, with the call's inputs mapped field for field onto
 * PromptCall, and the worker takes `prompt`'s answer, mapped field for field, exactly as it takes the window's.
 * Asking again after a wrong master password is a call too (see PromptAnswer).
 * The rig calls this once at the start of every worker life. Today: the worker has no prompt, so nothing is put in.
 */
export async function usePrompt(rig: PkxRig, prompt: TestPrompt): Promise<void> {
  (await rig.bg()).usePasskeyPrompt((call: PromptCall) => prompt({ site: call.site, rpId: call.rpId, kind: call.kind, accountName: call.accountName, candidates: call.candidates, excluded: call.excluded, verify: call.verify, locked: call.locked }));
}

/**
 * PLACEHOLDER. The credential an answer to the page script carries, in the JSON form a site reads it in
 * (RegistrationResponseJSON or AuthenticationResponseJSON: id, rawId, response, type), or null when the answer carries
 * none. `message` is one message exactly as it reached the page script's port. Today: no answer carries one.
 */
export function credentialIn(message: unknown): Record<string, unknown> | null {
  return (message as { credential?: Record<string, unknown> } | null)?.credential ?? null;
}

/**
 * PLACEHOLDER. Every passkey whose private key, sealed or not, the worker keeps at rest on this device: in lasting
 * storage, which outlives the browser (storage.local, IndexedDB), each opened: its credential id (base64url) and its
 * rpId. The vault the worker reads from the server, held in storage.session (memory-backed, gone at browser exit), is
 * not at rest. A create answers the site only once the server holds the passkey, so no passkey is ever kept at rest:
 * every test requires []. Read in the worker life the rig runs now. Today: the worker keeps none.
 */
export async function keptPasskeys(rig: PkxRig): Promise<{ credentialId: string; rpId: string }[]> {
  void rig;
  return [];
}

/**
 * PLACEHOLDER. What andvari tells the person now about the passkey whose credential id (base64url) is `credentialId`,
 * made here: the structure the prompt window or the popup reads, never its words. "saved" for the saved line, "replaced"
 * for the saved line that says it replaced an earlier one, "notSent" for the line that says it is not saved yet,
 * "saveFailed" for the line that says andvari could not save it and the site already has it, null for none of these.
 * The line for a create the server did not take (nothing made, the site given none) is none of these: null.
 * Today: nothing is told.
 */
export async function shownFor(rig: PkxRig, credentialId: string): Promise<"saved" | "replaced" | "notSent" | "saveFailed" | null> {
  return (await rig.bg()).passkeyShownFor(credentialId);
}

/**
 * PLACEHOLDER. The passkey part of the sign-out warning: how many passkeys it counts as not sent yet, read from the
 * worker exactly as the popup reads it before it asks the person to sign out. No passkey ever waits to be sent (a
 * create the server does not take keeps nothing), so every test requires 0. Today: none is counted.
 */
export async function unsentAtSignOut(rig: PkxRig): Promise<number> {
  void rig;
  return 0;
}

/**
 * The browser telling the worker that the page in `frame` stopped waiting (it was closed or moved on): whatever events
 * the browser fires then, as the worker hears them. Today: the rig fires the ones a browser fires (the page's own abort
 * of the request's signal, the tab's removal, the frame's ports closing).
 */
export async function leftBy(rig: PkxRig, frame: PageFrame): Promise<void> {
  await rig.leave(frame);
}
