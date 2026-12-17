import { readFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";
import { f3Accounts, OTHER_USER, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { enterVault, OperatorAccountError } from "../ui/opensession";
import { type OpenedAccount, wipeOpened } from "./accountopen";
import { signIn, unlockSession } from "./onboardflow";
import { card, EMAIL, FORMS, keysJson, OperatorWire, ORIGIN, PASSWORD, pinnedTo, trapContext, wrapKeyOf } from "./operatorstep.web.testkit";
import type { PinStore, WebPin } from "./pinstore";
import type { SessionKeys } from "./sessionwrap";

/**
 * The operator account in the web vault once the identity step exists, for every genesis form the operator account can
 * have (version 2 with no step, version 2 with its step served beside it, version 3), and the account a handover made the
 * operator. The identity step's exception (a version-2 genesis opening with its step) is never the web's: the operator
 * account never signs in on the web (spec 05, the operator signing key row; the onboarding and trust design, 2026-11-15,
 * operator views desktop and command line only, section 12.2 rule 7). The web keeps what it does today:
 *
 * - the vault never opens: the road refuses before the vault (the sign-in's or the unlock's refusal), or the vault's
 *   entry refuses the account the newest verified card names (`OperatorAccountError`), in a context where anything past
 *   that check would throw;
 * - nothing is stored: nothing past that check is reached, and a refusal before the vault hands nothing on;
 * - the session ends: the sign-in form ends the sign-in's own session at each of these refusals, and the vault's entry
 *   ends it at its refusal (source guard below).
 *
 * Which line the person is shown is NOT pinned here (a separate folder holds that, for a version-2 operator with no
 * step). Change an assertion only with a written security review.
 */

let alice: RigAccount;
let bob: RigAccount;
let salt: Uint8Array;
let wk: Uint8Array;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  salt = randomBytes(16);
  wk = await wrapKeyOf(salt);
});

/**
 * How each road may end for the operator account: refused by the sign-in or the unlock as the operator account or as an
 * identity fault, or refused by the vault's entry with nothing kept. The sign-in form ends the sign-in's own session at
 * each of these, and the vault's entry ends it at its refusal (source guard below). Anything else (the vault opened, an
 * entry that failed otherwise, a wrong password, a refused pin) is not a refusal of the account and fails.
 */
const REFUSED = ["refused at the vault's entry", "refused: operator", "refused: identity_fault"];

/** Card 0 names alice as the operator: she set the instance up. */
const aliceFromCardZero = (): Uint8Array[] => [card(alice, 0, null, alice, USER)];

/** A handover: card 0 names bob; card 1, signed by bob, names alice. Pinned at card 0; the server then serves both. */
async function pinnedBeforeAHandover(): Promise<PinStore> {
  const card0 = card(bob, 0, null, bob, OTHER_USER);
  const served = [card0];
  const pins = await pinnedTo(served);
  served.push(card(bob, 1, card0, alice, USER));
  return pins;
}

/** Entering the vault with an account a road opened: the operator refusal, or what it did instead. The account is wiped. */
async function entered(pins: PinStore, opened: OpenedAccount, pin: WebPin, wrap: SessionKeys): Promise<string> {
  try {
    await enterVault(trapContext(pins), { opened, keys: { kdfSalt: wrap.kdfSalt }, wrap, email: EMAIL, pin, cardNotice: null });
    return "the vault opened";
  } catch (e) {
    return e instanceof OperatorAccountError ? "refused at the vault's entry" : `the entry threw: ${e instanceof Error ? e.message : String(e)}`;
  } finally {
    wipeOpened(opened);
  }
}

describe("the operator account in the web vault, every genesis form: the vault never opens, the session ends, nothing is stored", () => {
  /**
   * PROVES: a sign-in the server answers with the operator role, in each genesis form, is refused (the sign-in form then
   * ends the sign-in's own session) or refused at the vault's entry with nothing kept: the vault never opens.
   * RED TODAY: no. Green at base, guard: the role is refused before anything of the account is opened.
   * GREEN WITH: the identity step change, which must keep it (no web exception).
   */
  it.each(FORMS)("%s: a sign-in answered with the operator role", async (form) => {
    const pins = await pinnedTo(aliceFromCardZero());
    const wire = new OperatorWire(keysJson(alice, form, salt, wk), "operator");
    const r = await signIn({ wire, pins, origin: ORIGIN, email: EMAIL, password: PASSWORD, deviceName: "Firefox", session: null, knownIdentityPub: null });
    const outcome = r.kind === "opened" ? await entered(pins, r.opened, r.pin, r.wrap) : `refused: ${r.kind}`;
    expect(REFUSED, `${form}: the operator account is refused, the vault never opens`).toContain(outcome);
  });

  /**
   * PROVES: a sign-in whose newest verified card names the account as operator while the server's role still says
   * member (a handover the server has not caught up with, or a server that says member), in each genesis form: the
   * sign-in is refused (the form then ends its session) or the vault's entry refuses the account, nothing kept.
   * RED TODAY: no. Green at base, guard: a version-2 genesis is refused by the genesis check; a version-3 genesis opens
   * and the vault's entry refuses it by the card.
   * GREEN WITH: the identity step change, which must keep it.
   */
  it.each(FORMS)("%s: a sign-in whose newest verified card names the account, the role still member", async (form) => {
    const pins = await pinnedBeforeAHandover();
    const wire = new OperatorWire(keysJson(alice, form, salt, wk), "member");
    const r = await signIn({ wire, pins, origin: ORIGIN, email: EMAIL, password: PASSWORD, deviceName: "Firefox", session: null, knownIdentityPub: null });
    const outcome = r.kind === "opened" ? await entered(pins, r.opened, r.pin, r.wrap) : `refused: ${r.kind}`;
    expect(pins.pinFor(ORIGIN)?.operator, `${form}: the fixture: the sign-in settled the pin at the handover`).toBe(USER);
    expect(REFUSED, `${form}: the operator account is refused, the vault never opens`).toContain(outcome);
  });

  /**
   * PROVES: the unlock of a session the browser holds, after a handover made its account the operator (an unlock
   * carries no role), in each genesis form: the vault never opens and nothing is stored (the unlock refuses, or the
   * vault's entry refuses the account by the card in a context where anything past that check throws).
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which must keep it. Not pinned here: whether the unlock card ends the held
   * session at its refusal (with a version-2 genesis it shows the identity fault and keeps the session).
   */
  it.each(FORMS)("%s: the unlock of a held session after a handover", async (form) => {
    const pins = await pinnedBeforeAHandover();
    await pins.refresh(ORIGIN);
    expect(pins.pinFor(ORIGIN)?.operator, `${form}: the fixture: the pin is at the handover`).toBe(USER);
    const wire = new OperatorWire(keysJson(alice, form, salt, wk), "member");
    const r = await unlockSession({ wire, pins, origin: ORIGIN, userId: USER, password: PASSWORD, knownIdentityPub: null });
    const outcome = r.kind === "opened" || r.kind === "opened_from_copy" ? await entered(pins, r.opened, r.pin, r.wrap) : `refused: ${r.kind}`;
    expect(REFUSED, `${form}: the operator account is refused, the vault never opens`).toContain(outcome);
  });

  /**
   * PROVES: the session ends at each refusal above: the sign-in form ends the sign-in's own session when the sign-in is
   * refused as the operator account or as an identity fault; the vault's entry, refusing the operator account, wipes the
   * opened keys and ends the session; and an open vault whose card refresh comes to name its account (a handover) is
   * ended by the client with the server's revocation ("user").
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which must keep these lines (moving one needs a written security review).
   */
  it("the session ends at each of these refusals (source guard)", () => {
    const read = (p: string) => readFileSync(new URL(p, import.meta.url), "utf8");
    const welcome = read("../ui/Welcome.tsx");
    expect(welcome, "the sign-in form: refused as the operator account").toMatch(/case "operator":\n\s*void abandonSignIn\(ctx\.client, flow\);/);
    expect(welcome, "the sign-in form: refused as an identity fault").toMatch(/case "identity_fault": \{\n\s*void abandonSignIn\(ctx\.client, flow\);/);
    expect(welcome, "the vault's entry: the operator refusal wipes the keys and ends the session").toMatch(
      /if \(!\(e instanceof OperatorAccountError\)\) throw e;\n\s*endOperator\(ctx, onForget, refuseOperator, c\);/,
    );
    expect(welcome, "the operator's end: the keys are wiped and the session ended").toMatch(
      /function endOperator\(ctx: WebContext, [^\n]*\{\n\s*if \(refuseOperator !== undefined\) \{[\s\S]*?\n\s*\}\n\s*if \(c\.opened !== undefined\) wipeOpened\(c\.opened\);\n\s*void abandonSignIn\(ctx\.client, c\.flow\);/,
    );
    const app = read("../ui/App.tsx");
    expect(app, "an open vault: ended by the client and revoked at the server").toMatch(
      /pins\.onPinned\(\(pin\) => \{\n\s*if \(storedCardNamesOperator\(ctx\.pins, ctx\.origin, vaultUserId\)\) void endByClient\([A-Z_]+, "user"\);/,
    );
  });
});
