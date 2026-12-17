// The browser extension's genesis check has no operator exception, once the identity step exists: the operator
// account's honest version-2 genesis is refused `bad_statement` by the extension's own verifier, for the account's own
// keys, its session's account and its pinned instance (the verifier takes no operator and no step). The identity step's
// exception belongs to the desktop app and the command line only: the extension never signs in as the operator account
// (the onboarding and trust design, 2026-11-15, section 12.2 rule 7).
//
// The step needs no reader in the extension: today no product file of the extension names the step's field or its
// purpose. A file that starts to read the step is a change for a written security review, and turns the source guard
// below red. Change an assertion only with a written security review.
import { strict as assert } from "node:assert";
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { test } from "node:test";
import nacl from "tweetnacl";
import { ownKeysFromSeed, verifyGenesis } from "./genesis.ts";
import { b64Encode } from "./statement.ts";

const utf8 = (s: string): Uint8Array => new TextEncoder().encode(s);
const seed = crypto.getRandomValues(new Uint8Array(32));
const own = ownKeysFromSeed(seed);
const userId = crypto.randomUUID();
const instanceId = crypto.randomUUID();
const personalVaultId = crypto.randomUUID();
const signer = nacl.sign.keyPair.fromSeed(seed);

/** A signed frame of [statement] under purpose 0x05 (spec 01 section 5.1), signed with tweetnacl, from raw bytes. */
function signedFrame(statement: Uint8Array): Uint8Array {
  const head = Uint8Array.of(0x61, 0x76, 0x73, 0x02, 0x05);
  const domain = utf8("andvari/v2|signed-statement");
  const message = new Uint8Array([...domain, 0, ...head, ...signer.publicKey, ...statement]);
  return new Uint8Array([...head, ...signer.publicKey, ...nacl.sign.detached(message, signer.secretKey), ...statement]);
}

function genesis(version: 2 | 3): Uint8Array {
  const pq = version === 3 ? `"kemKey":"${Buffer.from(own.ekSha256).toString("hex")}","pqSig":"none",` : "";
  const st =
    `{"v":${version},"purpose":"account-genesis","userId":"${userId}","identityKey":"${b64Encode(own.identityPub)}",${pq}` +
    `"instanceId":"${instanceId}","personalVaultId":"${personalVaultId}","createdAt":1700000000000}`;
  return signedFrame(utf8(st));
}

const ctx = { own, sessionUserId: userId, pinnedInstanceId: instanceId, servedPersonalVaultId: personalVaultId };

/*
 * PROVES: the extension's verifier refuses the account's honest version-2 genesis `bad_statement`.
 * RED TODAY: no. Green at base, guard: the extension reads the genesis at version 3 only.
 * GREEN WITH: the identity step change, which must keep it.
 */
test("a version-2 genesis is bad_statement at the extension's genesis check", () => {
  const r = verifyGenesis(genesis(2), ctx);
  assert.deepEqual(r.ok ? "ok" : r.verdict, "bad_statement");
});

/*
 * PROVES (control): the same verifier takes the same account's honest version-3 genesis: the refusal above is the
 * version's, not the test's keys.
 * RED TODAY: no. Green at base.
 * GREEN WITH: the identity step change, which must keep it.
 */
test("control: the extension's genesis check takes the honest version-3 genesis", () => {
  const r = verifyGenesis(genesis(3), ctx);
  assert.equal(r.ok ? "ok" : r.verdict, "ok");
});

/*
 * PROVES: no product file of the extension (every .ts file under extension/src but tests, test kits and the testing
 * folder) names the identity step's field (`identityStep`) or its purpose (`identity-step`): the extension has no
 * reader of the step, so no exception can rest on one.
 * RED TODAY: no. Green at base, guard.
 * GREEN WITH: the identity step change, which leaves the extension as it is. A reader of the step in the extension
 * needs a written security review first.
 */
test("no product file of the extension reads the identity step (source guard)", () => {
  const root = fileURLToPath(new URL(".", import.meta.url));
  const named: string[] = [];
  const walk = (dir: string, rel: string): void => {
    for (const e of readdirSync(dir, { withFileTypes: true })) {
      if (e.isDirectory()) {
        if (e.name !== "testing" && e.name !== "node_modules") walk(join(dir, e.name), rel + e.name + "/");
      } else if (e.name.endsWith(".ts") && !/\.(test|testkit|testserver)\.ts$/.test(e.name)) {
        const text = readFileSync(join(dir, e.name), "utf8");
        if (text.includes("identityStep") || text.includes("identity-step")) named.push(rel + e.name);
      }
    }
  };
  walk(root, "");
  assert.deepEqual(named, [], "product files that name the identity step");
});
