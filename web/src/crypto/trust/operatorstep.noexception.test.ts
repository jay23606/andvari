import { readdirSync, readFileSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { beforeAll, describe, expect, it } from "vitest";
import { decodeAccountKeys } from "../../api/wire";
import { openAccount, wipeOpened } from "../../vault/accountopen";
import { FORMS, keysJson, servedForm, wrapKeyOf } from "../../vault/operatorstep.web.testkit";
import { f3Accounts, INSTANCE, PERSONAL_VAULT, type RigAccount, USER } from "../accountf3rig.testkit";
import { fromB64 } from "../bytes";
import { randomBytes } from "../provider";
import { initSodium } from "../sodium";
import { verdictOf } from "./checked";
import { verifyGenesis } from "./genesis";

/**
 * The web vault's unlock check has no operator exception, once the identity step exists: a version-2 genesis is the
 * identity fault `bad_statement` at the web's genesis check and at its one open, whoever the account is, with or without
 * its honest step served beside it. The identity step's exception belongs to the desktop app and the command line only:
 * the operator account never opens on the web (spec 05, the operator signing key row; the onboarding and trust design,
 * 2026-11-15, section 12.2 rule 7).
 *
 * The step needs no reader on the web: today no product file of the web names the step's field or its purpose (the web's
 * decoders build the account keys from the fields they know, so a served step is dropped unread). A web file that starts
 * to read the step is a change for a written security review, and turns the source guard below red.
 *
 * Change an assertion only with a written security review.
 */

let alice: RigAccount;
let salt: Uint8Array;
let wk: Uint8Array;

beforeAll(async () => {
  await initSodium();
  [alice] = f3Accounts() as [RigAccount];
  salt = randomBytes(16);
  wk = await wrapKeyOf(salt);
});

const V2_FORMS = FORMS.filter((f) => f !== "version 3");

describe("the web's unlock check has no operator exception", () => {
  /**
   * PROVES: the web's genesis check refuses the operator account's honest version-2 genesis `bad_statement`, for the
   * account's own keys and pinned instance (the check takes no operator and no step).
   * RED TODAY: no. Green at base, guard: the web reads purpose 0x05 at version 3 only.
   * GREEN WITH: the identity step change, which must keep it.
   */
  it("a version-2 genesis is bad_statement at the web's genesis check", () => {
    const frame = fromB64(servedForm(alice, "version 2, no step").genesis);
    const v = verifyGenesis(frame, {
      signPub: alice.signPub.slice(), identityPub: alice.identityPub.slice(), ekSha256: alice.ekSha256.slice(), userId: USER, instanceId: INSTANCE,
      personalVaultId: PERSONAL_VAULT,
    });
    expect(verdictOf(v)).toBe("bad_statement");
  });

  /**
   * PROVES: the web's one open (every unlock, sign-in and copy funnels into it) refuses the operator account's honest
   * version-2 genesis as the identity fault `bad_statement`, with no step and with its honest step served beside it
   * (decoded by the web's own decoder from the answer as a server serves it), and opens nothing.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which must keep it.
   */
  it.each(V2_FORMS)("%s: the web's open is the identity fault bad_statement", async (form) => {
    const uvk = randomBytes(32);
    const keys = decodeAccountKeys(keysJson(alice, form, salt, wk, uvk));
    const r = await openAccount(USER, uvk.slice(), keys, INSTANCE, null, () => false);
    if (r.kind === "opened") wipeOpened(r.account);
    expect(r, `${form}: the open refuses`).toEqual({ kind: "identity_fault", reason: "bad_statement" });
  });

  /**
   * PROVES (control): the same open takes the same account's honest version-3 genesis: the refusal above is the
   * version's, not the rig's keys.
   * RED TODAY: no. Green at base.
   * GREEN WITH: the identity step change, which must keep it.
   */
  it("control: the web's open takes the honest version-3 genesis", async () => {
    const uvk = randomBytes(32);
    const r = await openAccount(USER, uvk.slice(), decodeAccountKeys(keysJson(alice, "version 3", salt, wk, uvk)), INSTANCE, null, () => false);
    expect(r.kind).toBe("opened");
    if (r.kind === "opened") wipeOpened(r.account);
  });

  /**
   * PROVES: no product file of the web (everything under web/src but tests, test kits and their folders) names the
   * identity step's field (`identityStep`) or its purpose (`identity-step`): the web has no reader of the step, so no
   * exception can rest on one.
   * RED TODAY: no. Green at base, guard.
   * GREEN WITH: the identity step change, which leaves the web as it is. A web reader of the step needs a written
   * security review first.
   */
  it("no product file of the web reads the identity step (source guard)", () => {
    const root = fileURLToPath(new URL("../..", import.meta.url));
    const testOnly = new Set(["testkit", "testing", "e2e", "journeys"]);
    const named: string[] = [];
    const walk = (dir: string): void => {
      for (const e of readdirSync(dir, { withFileTypes: true })) {
        const p = join(dir, e.name);
        if (e.isDirectory()) {
          if (!testOnly.has(e.name)) walk(p);
        } else if (/\.tsx?$/.test(e.name) && !/\.(test|testkit|fixture)\.tsx?$/.test(e.name)) {
          const text = readFileSync(p, "utf8");
          if (text.includes("identityStep") || text.includes("identity-step")) named.push(relative(root, p));
        }
      }
    };
    walk(root);
    expect(named, "product files that name the identity step").toEqual([]);
  });
});
