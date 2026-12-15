import { readFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";
import { f3Accounts, OTHER_USER, type RigAccount, USER } from "../crypto/accountf3rig.testkit";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { wipeOpened } from "./accountopen";
import { signIn, unlockSession } from "./onboardflow";
import { UNLOCK_OPERATOR_KIND } from "./operatorfirst.seam.testkit";
import { FIRST_EMAIL, FIRST_ORIGIN, FIRST_PASSWORD, firstCard, firstPinnedTo, firstWrapKey, FirstWire, v2KeysJson } from "./operatorfirst.web.testkit";
import type { PinStore } from "./pinstore";

/**
 * Which refusal comes first in the web vault for the operator account whose genesis is version 2 and that has taken no
 * identity step: the operator refusal, on every road, before the genesis is weighed. The person is shown the operator
 * line (the account can only be used in the desktop app or the command line), never the identity fault's, and the
 * session ends.
 *
 * The operator account never signs in on the web (spec 05, the operator signing key row; the onboarding and trust
 * design, 2026-11-15, section 12.2 rule 7), and the account the newest verified card names as operator is that account
 * whatever its genesis. A version-2 genesis is refused by the genesis check of every account no card names as operator;
 * for the operator account the operator refusal is the true one, and it has to come first.
 *
 * The name not built yet is in `operatorfirst.seam.testkit.ts`. Change an assertion only with a written review.
 */

let alice: RigAccount;
let bob: RigAccount;
let salt: Uint8Array;
let wk: Uint8Array;

beforeAll(async () => {
  await initSodium();
  [alice, bob] = f3Accounts() as [RigAccount, RigAccount];
  salt = randomBytes(16);
  wk = await firstWrapKey(salt);
});

/** A handover: card 0 names bob; card 1, signed by bob, names alice. Pinned at card 0; the server then serves both. */
async function pinnedBeforeAHandover(): Promise<PinStore> {
  const card0 = firstCard(bob, 0, null, bob, OTHER_USER);
  const served = [card0];
  const pins = await firstPinnedTo(served);
  served.push(firstCard(bob, 1, card0, alice, USER));
  return pins;
}

const read = (p: string) => readFileSync(new URL(p, import.meta.url), "utf8");

describe("the operator account with a version-2 genesis and no step: the operator refusal comes first on the web", () => {
  /**
   * PROVES: a sign-in the server answers with the operator role is the operator refusal (`operator`), not the identity
   * fault: the role is read before the genesis.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the change that puts the operator refusal first, which keeps it.
   */
  it("a sign-in answered with the operator role is the operator refusal", async () => {
    const pins = await firstPinnedTo([firstCard(alice, 0, null, alice, USER)]);
    const r = await signIn({
      wire: new FirstWire(v2KeysJson(alice, salt, wk), "operator"), pins, origin: FIRST_ORIGIN, email: FIRST_EMAIL, password: FIRST_PASSWORD,
      deviceName: "Firefox", session: null, knownIdentityPub: null,
    });
    if (r.kind === "opened") wipeOpened(r.opened);
    expect(r.kind).toBe("operator");
  });

  /**
   * PROVES: a sign-in whose newest verified card names the account as operator while the server's role still says
   * member is the operator refusal (`operator`, the kind the sign-in form answers with the operator line and the end of
   * the sign-in's session), not the identity fault: the card is read before the genesis.
   * RED TODAY: yes: `identity_fault` (the account's open runs before the card's operator check, at the vault's entry).
   * GREEN WITH: the change that puts the operator refusal first on the web's sign-in.
   */
  it("a sign-in whose newest verified card names the account, the role still member, is the operator refusal", async () => {
    const pins = await pinnedBeforeAHandover();
    const r = await signIn({
      wire: new FirstWire(v2KeysJson(alice, salt, wk), "member"), pins, origin: FIRST_ORIGIN, email: FIRST_EMAIL, password: FIRST_PASSWORD,
      deviceName: "Firefox", session: null, knownIdentityPub: null,
    });
    if (r.kind === "opened") wipeOpened(r.opened);
    expect(pins.pinFor(FIRST_ORIGIN)?.operator, "the fixture: the sign-in settled the pin at the handover").toBe(USER);
    expect(r.kind).toBe("operator");
  });

  /**
   * PROVES: the unlock of a session the browser holds, after a handover made its account the operator, is the operator
   * refusal (the seam's kind), not the identity fault.
   * RED TODAY: yes: `identity_fault` (the account's open runs first; the unlock has no operator refusal).
   * GREEN WITH: the change that puts the operator refusal first on the web's unlock, and the seam entry naming its kind.
   */
  it("the unlock of a held session after a handover is the operator refusal", async () => {
    const pins = await pinnedBeforeAHandover();
    await pins.refresh(FIRST_ORIGIN);
    expect(pins.pinFor(FIRST_ORIGIN)?.operator, "the fixture: the pin is at the handover").toBe(USER);
    const r = await unlockSession({ wire: new FirstWire(v2KeysJson(alice, salt, wk), "member"), pins, origin: FIRST_ORIGIN, userId: USER, password: FIRST_PASSWORD, knownIdentityPub: null });
    if (r.kind === "opened" || r.kind === "opened_from_copy") wipeOpened(r.opened);
    expect(r.kind).toBe(UNLOCK_OPERATOR_KIND);
  });

  /**
   * PROVES: the sign-in form answers the operator refusal with the operator line (`OPERATOR_NOT_ON_WEB`) and ends the
   * sign-in's own session.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the change, which keeps it.
   */
  it("the sign-in form shows the operator line and ends the session at the operator refusal (source guard)", () => {
    expect(read("../ui/Welcome.tsx")).toMatch(/case "operator":\n\s*void abandonSignIn\(ctx\.client, flow\);\n\s*setErr\(OPERATOR_NOT_ON_WEB\);/);
  });

  /**
   * PROVES: the unlock card answers the unlock's operator refusal (the seam's kind) with the operator line
   * (`OPERATOR_NOT_ON_WEB`) and ends the held session, as every other refusal of the operator account on the web does:
   * in the unlock card's switch over the unlock's answer, the case of that kind names the line and an end of the session.
   * RED TODAY: yes: the unlock card has no such case.
   * GREEN WITH: the change that puts the operator refusal first on the web's unlock.
   */
  it("the unlock card shows the operator line and ends the held session at the operator refusal (source guard)", () => {
    const welcome = read("../ui/Welcome.tsx");
    const start = welcome.indexOf("await unlockSession(");
    const end = welcome.indexOf("<CaptureGate", start);
    expect(start, "the fixture: the unlock card calls the unlock").toBeGreaterThan(0);
    expect(end, "the fixture: the unlock card's handler ends before its gate").toBeGreaterThan(start);
    const card = welcome.slice(start, end);
    const at = card.indexOf(`case "${UNLOCK_OPERATOR_KIND}":`);
    expect(at, "the unlock card answers the operator refusal").toBeGreaterThanOrEqual(0);
    const next = card.indexOf("case \"", at + 1);
    const body = card.slice(at, next < 0 ? undefined : next);
    expect(body, "with the operator line").toContain("OPERATOR_NOT_ON_WEB");
    expect(body, "and the end of the held session").toMatch(/abandonSignIn\(|onForget\(|endByClient\(|refuseOperator\(/);
  });
});
