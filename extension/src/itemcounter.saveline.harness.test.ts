// node --test. A save over a flagged row of a shared vault while the item's archived versions cannot be read, through the
// real background.ts driven by testing/bgharness.ts: nothing of the item is sent, and the save answers as one that failed
// and may be tried again, so the page shows the retryable line. It never answers as the shared vault's refusal, which
// the vault did not make, and the banner never turns into the refused vault's offer. The write gate's own refusal of the
// same save still answers as the shared vault's, with its line.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import * as E from "./errors.ts";
import { originKeyFor } from "./serverurl.ts";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { caughtAndSaved, counterServer, filled, loginAt, seedAt, sent, serveAt, SITE, TAB } from "./testing/itemcounterkit.ts";
import { FAILURES, offered, versionsRoute } from "./testing/itemcountercheckkit.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

/** The password of the flagged row: an edit made offline over the version at 1, sent late, that won as the row at 2. */
const LATE = "the late edit's password";

/** An unlocked session holding a writer's login of a verified shared vault at 1, then served it flagged at 2. */
async function flaggedInSharedVault() {
  let x = "";
  let v = "";
  const made: any = await signedInWorld({
    setup: ({ acct }: any) => {
      v = acct.addSharedVault({ role: "writer" });
      x = seedAt(acct, v, loginAt(1), 1);
    },
  });
  await settle(80);
  counterServer(made.server, made.acct);
  const versions = versionsRoute(made.server);
  const row = serveAt(made.acct, x, { ...loginAt(1), login: { ...loginAt(1).login, password: LATE } }, 2);
  row.conflict = true;
  await made.w.alarm("resync");
  assert.equal(await filled(made.w), LATE, "rig: the flagged row is the item");
  const recordName = vaultLogRecordName(originKeyFor(made.server.origin), made.acct.userId, v);
  /** The vault's held log turned to [flag], as a later read of it would leave it. */
  const standAs = (flag: string) => {
    const rec = made.world.trusted().get(recordName);
    assert.ok(rec !== undefined, "rig: the vault's log is held");
    made.world.trusted().set(recordName, { ...rec, flag });
  };
  /** The puts of the login the worker sent. */
  const putsOf = () => sent(made.server).filter((m: any) => m.op === "put" && m.itemId === x);
  return { ...made, versions, standAs, putsOf };
}

for (const failure of FAILURES) {
  test(`a save over a flagged row of a shared vault while its archived versions cannot be read (${failure}): nothing is sent, and it answers as a failed save, never as the shared vault's refusal`, async () => {
    const { w, versions, putsOf } = await flaggedInSharedVault();
    versions.fail = failure;
    const { caught, saved } = await caughtAndSaved(w, "shop-new");
    assert.equal(caught.pending?.updatesItemId !== undefined && caught.pending?.vaultShared === false, true, "rig: offered as an update of the shared login");
    assert.deepEqual(putsOf(), [], "nothing of the item is sent");
    assert.equal(saved.ok, false, "not said as saved");
    assert.equal(saved.code, "failed", "a save that failed and may be tried again");
    assert.equal(E.saveErrorCopy(saved.code, saved.reason), E.SAVE_FAILED, "the retryable line");
    const still = await offered(w);
    assert.ok(still, "the page still offers the save");
    assert.notEqual(still.vaultRefused, true, "never the refused vault's offer");
  });
}

test("the write gate's refusal of the same save still answers as the shared vault's, with its line", async () => {
  const { w, versions, standAs, putsOf } = await flaggedInSharedVault();
  versions.fail = null;
  const caught = await w.page({ type: "capturedCredential", username: "alice", password: "shop-new" }, TAB, SITE);
  assert.equal(caught.pending?.vaultShared, false, "rig: offered as an update while the log stood verified");
  standAs("failed:bad_signature");
  const offerSeq = (await w.page({ type: "pendingSave" }, TAB, SITE)).pending?.offerSeq;
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq }, TAB, SITE);
  assert.equal(saved.code, "shared_vault");
  assert.equal(E.saveErrorCopy(saved.code, saved.reason), E.SAVE_SHARED_VAULT);
  assert.deepEqual(putsOf(), [], "nothing is sent");
});
