import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { REVOKE_UNCONFIRMED } from "./session";
import { fill, UNSENT_LOST_MANY, UNSENT_LOST_ONE, UNSENT_SEND_FIRST_SIGN_IN, UNSENT_SEND_FIRST_UNLOCK, UNSENT_UNKNOWN } from "./copy";
import { SIGN_OUT_QUESTION, signOutQuestion, unsentArmStep } from "./SignOutLink";

/**
 * bug-web--0 (polish audit 2026-07-27): the revocation HELPER is unit-tested in session.test.ts,
 * but it only fixes the bug where it is CALLED — and its whole contract is positional (issue the
 * POST while the token pair is still held, i.e. before the teardown) and conditional (user
 * sign-out only; lock deliberately keeps the session, spec 05 T3). Neither survives a refactor
 * that a helper test would notice. Pinned on the source (the trash-purge/vault-copy idiom) —
 * these are component closures with no seam to call.
 */

const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const appTsx = readFileSync(here("./App.tsx"), "utf8");
const welcomeTsx = readFileSync(here("./Welcome.tsx"), "utf8");

/** Source of a `const <name> = useCallback(…)` closure, sliced to the next top-level const. */
function closure(src: string, name: string, until: string): string {
  const start = src.indexOf(`const ${name} = useCallback`);
  expect(start, `${name} moved or is no longer a useCallback — update the pin`).toBeGreaterThan(-1);
  const end = src.indexOf(`const ${until} = `, start);
  expect(end, `${until} moved — update the pin`).toBeGreaterThan(start);
  return src.slice(start, end);
}

describe("App.signOut — revokes before the local teardown, and only for a USER sign-out", () => {
  const signOut = closure(appTsx, "signOut", "lockChannelRef");

  it("routes the user sign-out through revokeForSignOut (revokeSessionBestEffort when a pair is held)", () => {
    // A14 review W1: with no pair left (a per-tab lock dropped it) the lock's own result is reported, and
    // nothing is POSTed unauthenticated — behaviour-tested in tabsession.test.ts.
    expect(signOut).toContain("revokeForSignOut(clientRef.current, lockRevokeRef.current, lockRevokeUnconfirmed(uid))");
  });

  it("gates it on kind === \"user\" — an expired/revoked session is already dead server-side", () => {
    expect(signOut).toMatch(/kind === "user" \? await revokeForSignOut\(/);
  });

  it("tells the member when the server did NOT confirm the revocation (security review 2026-10)", () => {
    // revokeSessionBestEffort resolves false when the server refused, was unreachable, or hung —
    // the local wipe still happens, but a stolen refresh token may still be live, so say so.
    expect(signOut).toContain("REVOKE_UNCONFIRMED");
    expect(signOut).toMatch(/revoked \? [^:]+ : /);
    expect(REVOKE_UNCONFIRMED).toMatch(/didn.t confirm/);
  });

  it("issues it BEFORE the teardown — logout() reads the pair synchronously at call time", () => {
    expect(signOut.indexOf("revokeForSignOut(")).toBeLessThan(signOut.indexOf("clearSession()"));
    expect(signOut.indexOf("revokeForSignOut(")).toBeLessThan(signOut.indexOf("setTokens(null)"));
  });
});

/**
 * Audit H33 named a web sign-out seam where the usage flush would run after the revocation. At
 * HEAD there is no such seam: Vault exposes NO sign-out control — its only App.signOut route is
 * `onRevoked` (a session already dead server-side, where no flush can land) — so a USER sign-out
 * is reachable only from the Unlock card, AFTER a lock has unmounted Vault and its unmount flush
 * has run with the tokens still held (a lock keeps them, spec 05 T3). The ledger's teardown flush
 * therefore always precedes the revocation on web without any sign-out hook. Pinned so that the
 * day someone adds a "Sign out" control to Vault, this test names the flush-before-revoke rule
 * (the G03/H33 shape on the natives and the extension) as the thing that control must honour.
 */
describe("App.signOut — the usage-ledger flush cannot be revoked out from under it (H33)", () => {
  const vaultTsx = readFileSync(here("./Vault.tsx"), "utf8");

  it("Vault has no sign-out seam — its Props expose onLock and onRevoked only", () => {
    const props = vaultTsx.slice(vaultTsx.indexOf("interface Props {"), vaultTsx.indexOf("export function Vault("));
    expect(props).toContain("onLock: (reason?: LockReason) => void;");
    expect(props).toContain("onRevoked: (kind: SessionEndKind) => void;");
    expect(props).not.toMatch(/onSignOut|onForget/);
  });

  it("the Vault unmount flushes the usage buffer BEFORE dispose, on a lock that keeps the tokens", () => {
    expect(vaultTsx).toContain("void usage.flush().finally(() => usage.dispose());");
    // With the offline copy on, App's lock keeps the persisted session + tokens (the "never
    // revokes" pins below), so this unmount flush rides a live pair; the user sign-out on the
    // Unlock card comes after it. Without it (A14, F5) the lock revokes — and lockPerTab awaits
    // the Vault's registered flush first, so the order holds there too (session.tokens.test.ts).
    expect(closure(appTsx, "lockLocal", "lock")).not.toContain("setTokens(null)");
  });
});

describe("App lock — a browser WITH the offline copy never revokes", () => {
  it("the lock path keeps the session server-side (spec 05 T3)", () => {
    // Locking drops this tab's KEYS only; the persisted session and its tokens survive so the
    // user comes back through the master-password-only Unlock card. Revoking here would turn
    // every auto-lock into a full sign-out on every device. A14 (F5): that is the
    // offline-copy-ON browser. Without the offline copy lockLocal hands over to lockPerTab, which
    // revokes THIS tab's pair and drops it (pinned in session.tokens.test.ts).
    expect(closure(appTsx, "lockLocal", "lock")).not.toContain("revokeSessionBestEffort");
    expect(closure(appTsx, "lock", "onRevoked")).not.toContain("revokeSessionBestEffort");
  });
});

describe("Welcome's two sign-out teardowns — the paths App.signOut cannot reach", () => {
  it("the kit gate's idle timeout revokes the not-yet-saved session before it leaves", () => {
    // The kit is shown before the session is persisted (design §10: before the vault opens), so App.signOut
    // cannot see it: the gate revokes and drops the pair itself (abandonSignIn), then hands the notice on.
    // The entry gate wraps the shared KitGate (ui/KitCard.tsx), which wipes the secret before it calls onTimeout.
    const gate = welcomeTsx.slice(welcomeTsx.indexOf("function EntryKitGate("), welcomeTsx.indexOf("async function rotateFor("));
    const t = gate.indexOf("onTimeout={() => {");
    expect(t).toBeGreaterThan(-1);
    const body = gate.slice(t, gate.indexOf("}}", t));
    expect(body.indexOf("void abandonSignIn(ctx.client, flow);")).toBeGreaterThan(-1);
    expect(body.indexOf("void abandonSignIn(ctx.client, flow);")).toBeLessThan(body.indexOf("onTimeout();"));
    const kitTsx = readFileSync(fileURLToPath(new URL("./KitCard.tsx", import.meta.url)), "utf8");
    const shared = kitTsx.slice(kitTsx.indexOf("export function KitGate("), kitTsx.indexOf("export function RotateKitCard("));
    const s = shared.indexOf("onTimeout={() => {");
    const sharedBody = shared.slice(s, shared.indexOf("}}", s));
    expect(sharedBody.indexOf("current.secret.fill(0);")).toBeGreaterThan(-1);
    expect(sharedBody.indexOf("current.secret.fill(0);")).toBeLessThan(sharedBody.indexOf("onTimeout();"));
  });
});

/**
 * Audit F07: the sign-out confirm fired ONLY when unsynced work existed, so a fully-synced device
 * took the whole destructive §E.4 path — session cleared, offline copy deleteDatabase'd — off one
 * click of "Sign out / use a different account", a control that reads like an account switcher.
 * Offline (train, outage, server down) that leaves the member unable to open their vault at all,
 * with no dialog and no warning. Both natives already confirmed unconditionally and named the
 * cost; the web is the twin that didn't, so it reuses their sentence verbatim.
 *
 * H135 (audit 2026-09-13) kept that gate and moved the ASKING out of App.signOut into the control
 * itself: `window.confirm` was the last native dialog in an app whose every other destructive
 * action arms an inline two-step confirm (the Editor's own comment: "house style — no native
 * dialogs"), it is unthemed and tab-blocking, and it cannot reach the persistent Announcer a
 * screen-reader user is listening to. So the gate now lives in SignOutLink, which BOTH user
 * sign-out seams (the Unlock card and the recovery-capture gate) render; App.signOut is the
 * unconditional wipe choke point. These pin all three legs — the probes, the sentence, and the
 * fact that nothing raises a dialog any more.
 */
describe("H135 — the sign-out confirm is the inline arm, and App.signOut raises no dialog", () => {
  const signOutLink = readFileSync(here("./SignOutLink.tsx"), "utf8");

  it("App.tsx CALLS no window.confirm (prose may still name the retired dialog)", () => {
    expect(appTsx).not.toMatch(/window\.confirm\s*\(/);
  });

  it("both user sign-out seams go through SignOutLink — nothing calls onForget()/onSignOut raw", () => {
    // The unlock card, its per-tab sign-in, and the card of a session the server ended (design §4.4), each saying how
    // to try sending unsent changes first from where the person is; and the card of a copy stopped after a jump of the
    // server's counter and the card of a held session of the account this browser's stored card names as the operator,
    // which offer no send-first line.
    expect(welcomeTsx.split("<SignOutLink userId={session.userId} onSignOut={() => onForget()} sendFirst={UNSENT_SEND_FIRST_SIGN_IN} />").length - 1).toBe(2);
    expect(welcomeTsx.split("<SignOutLink userId={session.userId} onSignOut={() => onForget()} sendFirst={UNSENT_SEND_FIRST_UNLOCK} />").length - 1).toBe(1);
    expect(welcomeTsx.split("<SignOutLink userId={session.userId} onSignOut={() => onForget()} />").length - 1).toBe(2);
    expect(welcomeTsx.split("<SignOutLink ").length - 1).toBe(5);
    // The old bare links are gone: a raw link would wipe with no confirm at all now.
    expect(welcomeTsx).not.toMatch(/className="link" onClick=\{\(\) => onForget\(\)\}/);
    expect(welcomeTsx).not.toMatch(/className="link" onClick=\{onSignOut\}/);
  });

  it("the armed label is the extension popup's, so both browser surfaces read identically", () => {
    expect(signOutLink).toContain('"Sign out? Click again to confirm"');
  });

  it("confirms on unsynced work OR a standing offline copy, not on unsynced work alone", async () => {
    // No queue, but a durable copy on the device: still a thing to lose ⇒ still asks.
    expect(await signOutQuestion("u1", { unsent: async () => 0, durable: async () => true })).toBe(SIGN_OUT_QUESTION);
    // Neither ⇒ one click, no confirm (the pre-F07 behaviour, kept for the device with nothing at stake).
    expect(await signOutQuestion("u1", { unsent: async () => 0, durable: async () => false })).toBeNull();
  });

  it("uses the natives' sentence, so all three clients state the same cost", () => {
    expect(SIGN_OUT_QUESTION).toBe(
      "Sign out of this device? This removes the vault copy and any unsynced changes from this device. You'll need your master password — and a connection to your server — to sign back in.",
    );
  });

  it("still names the unsynced count when there is one (breaker #9 — the queue dies with the cache)", async () => {
    expect(await signOutQuestion("u1", { unsent: async () => 1, durable: async () => false })).toBe(`${SIGN_OUT_QUESTION} ${UNSENT_LOST_ONE}`);
    expect(await signOutQuestion("u1", { unsent: async () => 4, durable: async () => true })).toBe(`${SIGN_OUT_QUESTION} ${fill(UNSENT_LOST_MANY, "4")}`);
  });

  it("a FAILED probe asks rather than wipes, and says that this browser cannot tell (never none)", async () => {
    const boom = async (): Promise<never> => {
      throw new Error("idb closed");
    };
    expect(await signOutQuestion("u1", { unsent: boom, durable: async () => false })).toBe(`${SIGN_OUT_QUESTION} ${UNSENT_UNKNOWN}`);
    expect(await signOutQuestion("u1", { unsent: async () => null, durable: async () => false })).toBe(`${SIGN_OUT_QUESTION} ${UNSENT_UNKNOWN}`);
    expect(await signOutQuestion("u1", { unsent: async () => 0, durable: boom })).toBe(SIGN_OUT_QUESTION);
  });

  it("says how to try sending them first, only when there are any or this browser cannot tell", async () => {
    expect(await signOutQuestion("u1", { unsent: async () => 2, durable: async () => true }, UNSENT_SEND_FIRST_UNLOCK)).toBe(
      `${SIGN_OUT_QUESTION} ${fill(UNSENT_LOST_MANY, "2")} ${UNSENT_SEND_FIRST_UNLOCK}`,
    );
    expect(await signOutQuestion("u1", { unsent: async () => null, durable: async () => true }, UNSENT_SEND_FIRST_SIGN_IN)).toBe(
      `${SIGN_OUT_QUESTION} ${UNSENT_UNKNOWN} ${UNSENT_SEND_FIRST_SIGN_IN}`,
    );
    expect(await signOutQuestion("u1", { unsent: async () => 0, durable: async () => true }, UNSENT_SEND_FIRST_UNLOCK)).toBe(SIGN_OUT_QUESTION);
  });

  it("nothing is deleted on a first click, and a count that moved since it arms again instead of signing out", () => {
    const two = { text: "two", unsent: 2 };
    expect(unsentArmStep(null, two)).toEqual({ act: false, armed: two }); // first click: armed, nothing done
    expect(unsentArmStep(two, { text: "two", unsent: 2 })).toEqual({ act: true, armed: null }); // second click, same count
    const three = { text: "three", unsent: 3 };
    expect(unsentArmStep(two, three)).toEqual({ act: false, armed: three }); // another tab queued one more meanwhile
    const unknown = { text: "?", unsent: null };
    expect(unsentArmStep(two, unknown)).toEqual({ act: false, armed: unknown }); // the count could no longer be read
    expect(unsentArmStep(unknown, { text: "?", unsent: null })).toEqual({ act: true, armed: null }); // told it cannot tell, confirmed
    expect(unsentArmStep(null, null)).toEqual({ act: true, armed: null }); // nothing at stake: one click
    expect(unsentArmStep(two, null)).toEqual({ act: true, armed: null }); // everything was sent meanwhile
  });

  it("no session id ⇒ nothing persisted to lose ⇒ no question", async () => {
    expect(await signOutQuestion(null)).toBeNull();
  });
});
