// node --test. A held conflict copy's later runs, through the real background.ts and the copy rig's server
// (testing/copyfilesrig.ts):
// - a copy put that landed while its answer was lost goes again under its one mutation id: the server applies it
//   once, and the file it left out is said once;
// - a source that opens to other bytes than the ones its kept header was first sealed for is never sealed behind that
//   header again: it counts as a file that did not open, and the copy lands without it on the 3rd such sync;
// - a sign-out while locked removes the held copies of the account the quick-unlock record names and no other account's,
//   and none when no record names an account;
// - a server that answers conflict to every put of the copy: the copy counts as landed, once, and nothing is copied again
//   from that answer;
// - a copy's first run held past the bound on the save's wait: the save is answered that the copy waits, and the run goes
//   on and lands the copy;
// - an answer to a held copy's put that comes after a sign-out, Forget this server or an account switch writes nothing,
//   in memory or at rest;
// - the save's conflict answer reaching the worker a second time (a minute on, or in the next worker life) after the
//   copy's first run sent part of its files: the copy goes on with the job it kept (its file keys and headers), the
//   server sees the very same bytes again, and one copy lands;
// - a source that does not open counts once per sync, never per run: a save's run on a sync that counted adds nothing;
// - a source download over the server's per-file limit plus its sealed overhead fails and the copy waits; a file at
//   the limit goes, and with no limit in the policy nothing is capped;
// - a source over that limit counts as a file that did not open: the copy goes without it on the 3rd sync, and its line
//   says so;
// - a new login's save, a new card's save and a card's update each say the copy line on their own result, with the saved
//   name (for an update, the card it saved, never the other version's name);
// - a load of the held records whose read began before the copy landed leaves them as the later writes left them: the
//   copy's line still said once and kept at rest, and once that line is dismissed nothing of the copy comes back;
// - a copy line the popup has dismissed is never written again: the save's conflict answered again, once the copy was
//   deleted elsewhere, holds, sends and says nothing of that copy.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { holdNextTrustedRead, passTime, reached, settle } from "./testing/bgharness.ts";
import { conflictCopyFileId, conflictCopyId } from "./conflictcopy.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation, type Ref } from "./testing/copyfilesrig.ts";
import { sealFile } from "./testing/copyfilebodies.ts";
import { adConflictCopy, conflictCopyKey, fromB64, open } from "./crypto.ts";
import { copyLeftOutLine, copyNoticeLine, copyNoticeLines } from "./saveoffer.ts";

type Notice = { copyId: string; kind: "save" | "totp"; itemName: string; fileNames: (string | null)[]; unopened?: (string | null)[]; dropped?: string };
type Status = { conflictCopiesWaiting?: number; copyNotices?: Notice[] };
type Answer = (inner: () => Response | null, body: { mutations: Mutation[] }) => Response | Promise<Response> | null;

const PIN = "Tq7#kw2pZ";
const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:")).sort();
/** Every held record at rest: its name and its sealed value. */
const heldAtRest = (rig: CopyRig): [string, unknown][] => heldNames(rig).map((k) => [k, rig.made.world.trusted().get(k)]);

/** The held record [name] opened with the account's own key, as the worker seals it; null where it does not open. */
function openHeld(rig: CopyRig, name: string): { job?: { files: { srcId: string; openFails?: number }[] } } | null {
  const copyId = name.slice(name.lastIndexOf(":") + 1);
  try {
    return JSON.parse(new TextDecoder().decode(open(conflictCopyKey(rig.acct.vaultKeys.get(rig.acct.personalVaultId)), fromB64(rig.made.world.trusted().get(name) as string), adConflictCopy(rig.acct.userId, copyId))));
  } catch {
    return null;
  }
}

/** The clash: the other device adds the receipt and changes the text; [arm] sets the server's answers; a password
 *  captured here is saved from the older revision, so the worker holds a copy of the other version and sends it. The
 *  save's answer comes once the copy's first run ends: answers the receipt and that answer, not awaited. */
async function clash(rig: CopyRig, arm: (receipt: Ref) => void = () => {}): Promise<{ receipt: Ref; saved: Promise<any> }> {
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  const doc: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] };
  rig.write(rig.x, doc);
  arm(receipt);
  await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  return { receipt, saved: rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE) };
}

/** The clash, its save answered ok, settled. */
async function clashSaved(rig: CopyRig, arm: (receipt: Ref) => void = () => {}): Promise<Ref> {
  const { receipt, saved } = await clash(rig, arm);
  const answer = await saved;
  assert.equal(answer?.ok, true, `the save itself lands: ${JSON.stringify(answer)}`);
  await settle(80);
  return receipt;
}

/** Every push that carries a put of the copy answered by [answer] (given the rig's own answer, to call or not); every
 *  other request as the rig answers it. */
function onCopyPush(rig: CopyRig, answer: Answer): void {
  const inner = rig.made.server.override as (m: string, path: string, body: any, headers: any) => Response | null;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    const copyPut = m === "POST" && path === "/api/v1/sync/push" && ((body?.mutations ?? []) as Mutation[]).some((x) => x.op === "put" && x.itemId !== rig.x);
    return copyPut ? answer(() => inner(m, path, body, headers), body) : inner(m, path, body, headers);
  };
}

/** The put of the copy held at the server until [release]; [reached] once it has come. */
function holdCopyPush(rig: CopyRig): { reached: Promise<void>; release: () => void } {
  let hit!: () => void;
  let free!: () => void;
  const reached = new Promise<void>((r) => (hit = r));
  const freed = new Promise<void>((r) => (free = r));
  onCopyPush(rig, (inner) => {
    hit();
    return freed.then(() => inner() as Response);
  });
  return { reached, release: () => free() };
}

// Would catch: a copy put that landed with its answer lost sent again under another id, so the server applies it twice,
// or the run that ends it saying nothing, or saying more than once, that a file was left out.
test("a copy put that landed with its answer lost goes again under its one id: the server applies it once, and the file it left out is said once", async () => {
  const rig = await CopyRig.make();
  rig.journal = true;
  try {
    let puts = 0;
    onCopyPush(rig, (inner) => {
      const landed = inner();
      // The first put lands on the server, and its answer never comes.
      return puts++ === 0 ? Promise.reject(new TypeError("fetch failed")) : landed;
    });
    await clashSaved(rig, (receipt) => void rig.withheld.add(receipt.id));
    assert.equal(rig.others().length, 1, `the put landed: ${rig.trail.join(" ")}`);
    let s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "with no answer, the worker still holds the copy");
    assert.deepEqual(s.copyNotices, [], "nothing is said yet");
    await rig.sync(1);
    s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "found landed");
    assert.deepEqual(copyNoticeLines(s.copyNotices), [copyLeftOutLine("save", ITEM_NAME, [RECEIPT_NAME])], "the file it left out is said");
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
    await rig.sync(1);
    assert.deepEqual((await status(rig)).copyNotices, [], "said once");
    assert.equal(rig.others().length, 1, "one copy");
    assert.equal(new Set(rig.copyPuts().map((m) => m.mutationId)).size, 1, "every put of it went under its one mutation id");
    assert.equal(rig.trail.filter((t) => t.startsWith("put:") && !t.startsWith(`put:${rig.x}:`)).length, 1, "the server applied it once");
  } finally {
    rig.dispose();
  }
});

// Would catch: a source sealed behind its kept header again for other bytes (one stream used for two plaintexts; the
// server refuses the upload under the taken id and the copy never lands), or such a source counted as anything but a
// file that did not open.
test("a source that opens to other bytes than its kept header was first sealed for is never sealed behind it again: it counts as not opening, and the copy lands without it on the 3rd such sync", async () => {
  const rig = await CopyRig.make();
  try {
    rig.refusePush = (ms) => (ms.some((m) => m.op === "put" && m.itemId !== rig.x) ? [503, "unavailable"] : null);
    const receipt = await clashSaved(rig);
    const name = heldNames(rig)[0]!;
    assert.equal(rig.trail.filter((t) => t.startsWith("upload:")).length, 2, `the first run sealed and sent both files: ${rig.trail.join(" ")}`);
    // The receipt now opens to other bytes under the same file key.
    const held = rig.files.get(receipt.id)!;
    rig.files.set(receipt.id, { ...held, body: sealFile(RECEIPT.map((b) => b ^ 0x5a), fromB64(receipt.fileKey)) });
    rig.refusePush = null;
    const from = rig.trail.length;
    await rig.sync(1);
    assert.equal(rig.others().length, 0, "nothing lands while the receipt does not open to the bytes it was first sealed for");
    assert.equal(openHeld(rig, name)?.job?.files.find((f) => f.srcId === receipt.id)?.openFails, 1, "one sync it did not open on, kept in the sealed record");
    await rig.sync(2);
    const later = rig.trail.slice(from);
    assert.deepEqual(later.filter((t) => t.startsWith("refused-upload:")), [], `never sealed behind its kept header for the other bytes: ${later.join(" ")}`);
    const copies = rig.others();
    assert.equal(copies.length, 1, `the 3rd such sync lands it: ${rig.trail.join(" ")}`);
    assert.deepEqual((rig.openRow(copies[0]!).attachments ?? []).map((a) => a.name), [PASSPORT_NAME], "without the receipt");
    const said = copyNoticeLines((await status(rig)).copyNotices);
    assert.deepEqual(said, [copyNoticeLine({ kind: "save", itemName: ITEM_NAME, fileNames: [], unopened: [RECEIPT_NAME] })], "said as a file that did not open");
  } finally {
    rig.dispose();
  }
});

/** A held copy of this account, and a record of another account planted beside it: answers both names. */
async function heldBesideAnother(rig: CopyRig): Promise<{ own: string; other: string }> {
  await clashSaved(rig, (receipt) => void rig.faulty.set(receipt.id, 500));
  const names = heldNames(rig);
  assert.equal(names.length, 1, "held");
  const own = names[0]!;
  const other = own.replace(`conflictCopy:${rig.acct.userId}:`, `conflictCopy:${crypto.randomUUID()}:`);
  assert.notEqual(other, own);
  rig.made.world.trusted().set(other, rig.made.world.trusted().get(own));
  return { own, other };
}

// Would catch: a locked sign-out removing every account's held copies on this device, or leaving the named account's.
test("a sign-out while locked removes the held copies of the account the quick-unlock record names, and no other account's", async () => {
  const rig = await CopyRig.make();
  try {
    const { own, other } = await heldBesideAnother(rig);
    assert.equal((await rig.w.popup({ type: "enrollQuickUnlock", pin: PIN })).ok, true);
    await rig.w.popup({ type: "lock" });
    assert.deepEqual(heldNames(rig), [own, other].sort(), "a lock keeps both");
    await rig.w.popup({ type: "signOut" });
    assert.deepEqual(heldNames(rig), [other], "only the named account's held copy goes");
  } finally {
    rig.dispose();
  }
});

// Would catch: a locked sign-out with no account known removing any held copy, its own account's or another's.
test("a sign-out while locked with no quick-unlock record naming an account removes no held copy", async () => {
  const rig = await CopyRig.make();
  try {
    const { own, other } = await heldBesideAnother(rig);
    await rig.w.popup({ type: "lock" });
    await rig.w.popup({ type: "signOut" });
    assert.deepEqual(heldNames(rig), [own, other].sort(), "none goes: no account is known");
  } finally {
    rig.dispose();
  }
});

// Would catch: a conflict answer on the copy's own put copied again as a displaced value (a copy of the copy at every
// run, never converging), or the copy held and sent again.
test("a server that answers conflict to every put of the copy: the copy counts as landed, once, and nothing is copied again from that answer", async () => {
  const rig = await CopyRig.make();
  try {
    onCopyPush(rig, (inner, body) => {
      const landed = inner();
      if (landed === null) return null;
      return (async () => {
        const j = await landed.json();
        const results = j.results.map((x: { mutationId: string }, i: number) => {
          const m = body.mutations[i]!;
          const row = rig.rows.find((w) => w.itemId === m.itemId);
          return m.itemId === rig.x || row === undefined ? x : { mutationId: x.mutationId, status: "conflict", newItemRev: row.rev, serverItem: { ...row, attachmentIds: [...row.attachmentIds] } };
        });
        return new Response(JSON.stringify({ ...j, results }), { status: 200, headers: { "content-type": "application/json" } });
      })();
    });
    await clashSaved(rig);
    await rig.sync(3);
    assert.equal(rig.others().length, 1, `one copy: ${rig.trail.join(" ")}`);
    assert.equal(rig.copyPuts().length, 1, "its put went once: landed at the first conflict answer");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "nothing waits");
    assert.deepEqual(s.copyNotices, [], "and nothing is said");
  } finally {
    rig.dispose();
  }
});

/** How long a save waits on its copy's first run in the worker (5 s), with room for a loaded machine. */
const FIRST_RUN_ANSWERED_WITHIN_MS = 9_000;

// Would catch: a save's answer held for the copy's whole first run (a slow server holds the page's toast, and a worker
// stopped mid-run leaves a save that landed answered as failed), or a run past the bound dropped instead of going on.
test("a copy's first run held past the bound: the save is answered that the copy waits, and the run still lands the copy after", async () => {
  const rig = await CopyRig.make();
  const held = holdCopyPush(rig);
  try {
    const { saved } = await clash(rig);
    await held.reached;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const answer = await Promise.race([saved, new Promise<"no answer">((r) => (timer = setTimeout(() => r("no answer"), FIRST_RUN_ANSWERED_WITHIN_MS)))]);
    clearTimeout(timer);
    assert.notEqual(answer, "no answer", "the save is answered while the copy's put is still held");
    assert.equal(answer?.ok, true, "the save itself lands");
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "its answer says the copy waits");
    assert.equal(rig.others().length, 0, "nothing has landed yet");
    assert.equal((await status(rig)).conflictCopiesWaiting, 1, "the copy is held");
    held.release();
    await settle(200);
    assert.equal(rig.others().length, 1, `the run goes on and lands the copy: ${rig.trail.join(" ")}`);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "nothing waits after");
    assert.deepEqual(s.copyNotices, [], "and nothing is said");
    assert.equal(rig.copyPuts().length, 1, "its put went once");
  } finally {
    held.release();
    rig.dispose();
  }
});

const ends: [string, (rig: CopyRig) => Promise<void>][] = [
  ["a sign-out", async (rig) => void (await rig.w.popup({ type: "signOut" }))],
  ["Forget this server", async (rig) => assert.equal((await rig.w.popup({ type: "forgetServer" })).ok, true)],
  [
    "an account switch",
    async (rig) => {
      await rig.w.popup({ type: "lock" });
      const bob = rig.made.server.addAccount({ email: "bob@example.com", password: "bob horse" });
      assert.equal((await rig.w.popup({ type: "unlock", email: bob.email, password: bob.password })).ok, true);
    },
  ],
];
for (const [what, end] of ends) {
  // Would catch: a held copy's completion (its given-up notice, its record, its removal) written after the session it
  // ran under ended, into the store or into the next session's memory.
  test(`an answer to a held copy's put that comes after ${what} writes nothing, in memory or at rest`, async () => {
    const rig = await CopyRig.make();
    try {
      const held = holdCopyPush(rig);
      // Once released, the put is refused for good: the run would say it given up and write that at rest.
      rig.refuseRow = (m) => (m.itemId !== rig.x ? "item_too_large" : null);
      const { saved } = await clash(rig);
      await held.reached;
      await end(rig);
      const atRest = heldAtRest(rig);
      held.release();
      await saved;
      await settle(200);
      assert.deepEqual(heldAtRest(rig), atRest, `${what}: nothing of the copy is written at rest after it`);
      const s = await status(rig);
      assert.deepEqual(s.copyNotices ?? [], [], `${what}: nothing is said`);
      assert.equal(s.conflictCopiesWaiting ?? 0, 0, `${what}: nothing is held in memory`);
    } finally {
      rig.dispose();
    }
  });
}

type KeptFile = { srcId: string; newId: string; newFileKey: string; header?: string; plainSha256?: string; plainLength?: number };

/** The first put of the login answered as the rig answers it; every later put of the login answered with that very
 *  answer (under the later put's mutation id), as the server answers a save it has seen from its journal. */
function answerSaveAgain(rig: CopyRig): void {
  const inner = rig.made.server.override as (m: string, path: string, body: any, headers: any) => Response | null;
  let first: Promise<Record<string, unknown>> | null = null;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    const ms = (body?.mutations ?? []) as Mutation[];
    if (m !== "POST" || path !== "/api/v1/sync/push" || !ms.some((x) => x.op === "put" && x.itemId === rig.x)) return inner(m, path, body, headers);
    if (first === null) {
      const res = inner(m, path, body, headers);
      if (res === null) return null;
      first = res.clone().json().then((j: { results: Record<string, unknown>[] }) => j.results[0]!);
      return res;
    }
    return first.then((r) => new Response(JSON.stringify({ rev: rig.acct.rev, results: [{ ...r, mutationId: ms[0]!.mutationId }] }), { status: 200, headers: { "content-type": "application/json" } }));
  };
}

const replays: [string, (rig: CopyRig) => Promise<void>][] = [
  ["a minute on, in the same worker life", async () => passTime(61_000)],
  ["in the next worker life", async (rig) => rig.restartWorker()],
];
for (const [when, between] of replays) {
  // Would catch: the copy made again for the same id (the save's conflict answer reaching the worker twice) as a new
  // job with fresh file keys and no kept header, overwriting the job kept at rest: its file the first run sent goes up
  // again as other bytes under the same id, which the server refuses, and the copy never lands.
  test(`the save's conflict answered again ${when}, after the copy's first run sent part of its files: the copy goes on with its kept job, the very same bytes, and lands once`, async () => {
    const rig = await CopyRig.make();
    try {
      answerSaveAgain(rig);
      // The receipt's copy id is taken at the server by other bytes: its upload is refused (a refusal the copy waits
      // on), after the passport went up.
      let taken = "";
      const { receipt, saved } = await clash(rig, (r) => {
        const copyId = conflictCopyId(rig.x, rig.acct.rev + 1);
        taken = conflictCopyFileId(copyId, r.id);
        rig.files.set(taken, { itemId: copyId, vaultId: rig.vaultId, body: new Uint8Array([1, 2, 3]) });
      });
      assert.equal((await saved)?.ok, true, "the save itself lands");
      await settle(80);
      const copyId = conflictCopyId(rig.x, rig.rows.find((w) => w.itemId === rig.x)!.rev);
      const passportUp = conflictCopyFileId(copyId, rig.passport!.id);
      assert.ok(rig.trail.includes(`upload:${passportUp}:${copyId}`), `the first run sent the passport: ${rig.trail.join(" ")}`);
      assert.ok(rig.trail.includes(`refused-upload:${taken}:attachment_id_taken`), `and not the receipt: ${rig.trail.join(" ")}`);
      const kept = (openHeld(rig, heldNames(rig)[0]!) as { job?: { files: KeptFile[] } } | null)?.job;
      assert.ok(kept !== undefined && kept.files.length === 2 && kept.files.every((f) => f.header !== undefined && f.plainSha256 !== undefined), "the job is kept at rest with each file's header and source");
      await between(rig);
      rig.files.delete(taken); // the receipt may go up now
      const from = rig.trail.length;
      // The same login saved again: the server answers with the very conflict it answered the first save with.
      await rig.w.page({ type: "capturedCredential", username: "alice", password: "shop-saved-again" }, TAB, SITE);
      const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
      const again = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE);
      assert.equal(again?.ok, true, `the second save lands: ${JSON.stringify(again)}`);
      await settle(80);
      await rig.sync(1);
      const later = rig.trail.slice(from);
      assert.deepEqual(later.filter((t) => t.startsWith("refused-upload:")), [], `no file of the copy goes up as other bytes under its id: ${later.join(" ")}`);
      const copies = rig.others();
      assert.equal(copies.length, 1, `one copy lands: ${rig.trail.join(" ")}`);
      assert.equal(rig.copyPuts().filter((m) => m.itemId === copyId).length, 1, "its put went once");
      const refs = rig.openRow(copies[0]!).attachments ?? [];
      assert.deepEqual(refs.map((a) => [a.id, a.fileKey]).sort(), kept.files.map((f) => [f.newId, f.newFileKey]).sort(), "under the file ids and keys the job kept");
      for (const [ref, plain] of [[refs.find((a) => a.name === PASSPORT_NAME), rig.passport && rig.plainOf(rig.passport)], [refs.find((a) => a.name === RECEIPT_NAME), rig.plainOf(receipt)]] as const) {
        const got = ref === undefined ? null : rig.plainOf(ref);
        assert.ok(got !== null && plain !== null && plain !== undefined && got.length === plain.length && got.every((b, i) => b === plain[i]), `${ref?.name}: opens to the other version's bytes`);
      }
    } finally {
      rig.dispose();
    }
  });
}

/** The login saved again on SITE, a password captured and its Update pressed: answers the save's answer. */
async function saveAgain(rig: CopyRig): Promise<any> {
  await rig.w.page({ type: "capturedCredential", username: "alice", password: "shop-saved-again" }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const again = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE);
  await settle(80);
  return again;
}

// Would catch: a source that does not open counted at every run rather than once per sync (a save's run on a sync that
// counted already adding one more), which leaves the file out of the copy after fewer than three syncs.
test("a source that does not open counts once per sync: a save's run on a sync that counted adds nothing, and the copy goes without it on the 3rd sync", async () => {
  const rig = await CopyRig.make();
  try {
    answerSaveAgain(rig);
    let receiptId = "";
    const { saved } = await clash(rig, (r) => {
      receiptId = r.id;
      const held = rig.files.get(r.id)!;
      rig.files.set(r.id, { ...held, body: held.body.map((b) => b ^ 0x5a) }); // downloads, and does not open
    });
    assert.equal((await saved)?.ok, true, "the save itself lands");
    await settle(80);
    const name = heldNames(rig)[0]!;
    const fails = (): number | undefined => openHeld(rig, name)?.job?.files.find((f) => f.srcId === receiptId)?.openFails;
    assert.equal(fails(), 1, "the save's run counts one sync");
    passTime(61_000);
    const from = rig.trail.length;
    assert.equal((await saveAgain(rig))?.ok, true, "the second save lands");
    assert.ok(rig.trail.slice(from).includes(`download:${receiptId}`), `the second save's run read the receipt again: ${rig.trail.slice(from).join(" ")}`);
    assert.equal(fails(), 1, "a save's run on a sync that counted adds nothing");
    await rig.sync(1);
    assert.equal(fails(), 2, "the next sync counts one more");
    assert.equal(rig.others().length, 0, "nothing lands before the 3rd sync");
    await rig.sync(1);
    const copies = rig.others();
    assert.equal(copies.length, 1, `the 3rd sync lands it: ${rig.trail.join(" ")}`);
    assert.deepEqual((rig.openRow(copies[0]!).attachments ?? []).map((a) => a.name), [PASSPORT_NAME], "without the receipt");
    assert.deepEqual(copyNoticeLines((await status(rig)).copyNotices), [copyNoticeLine({ kind: "save", itemName: ITEM_NAME, fileNames: [], unopened: [RECEIPT_NAME] })], "said as a file that did not open");
  } finally {
    rig.dispose();
  }
});

/** The client policy answered with [limit] as the server's per-file limit (none where undefined), read at an unlock. */
async function unlockWithFileLimit(rig: CopyRig, limit: number | undefined): Promise<void> {
  const inner = rig.made.server.override as (m: string, path: string, body: any, headers: any) => Response | null;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    if (m !== "GET" || path !== "/api/v1/client-policy") return inner(m, path, body, headers);
    const policy = { serverTime: Date.now(), autoLockSeconds: 900, clipboardClearSeconds: 30, ...(limit === undefined ? {} : { attachmentMaxBytes: limit }) };
    return new Response(JSON.stringify(policy), { status: 200, headers: { "content-type": "application/json" } });
  };
  await rig.w.popup({ type: "lock" });
  assert.equal((await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password }))?.ok, true, "unlocked");
  await settle(60);
}

// Would catch: a source download read whole whatever its size (no cap at the server's per-file limit), one over the cap
// that gives the copy up or sends it without the file instead of waiting, or a cap kept once the policy names no limit.
test("a source over the server's per-file limit plus its sealed overhead fails and the copy waits; with no limit in the policy it lands", async () => {
  const rig = await CopyRig.make();
  try {
    await unlockWithFileLimit(rig, 1_000);
    await clashSaved(rig);
    assert.equal(rig.others().length, 0, `nothing lands while its files are over the limit: ${rig.trail.join(" ")}`);
    assert.deepEqual(rig.trail.filter((t) => t.startsWith("upload:")), [], "nothing of the copy goes up");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the copy waits");
    assert.deepEqual(s.copyNotices, [], "and is not given up");
    await unlockWithFileLimit(rig, undefined);
    await rig.sync(1);
    assert.equal(rig.others().length, 1, `with no limit in the policy the copy lands: ${rig.trail.join(" ")}`);
    assert.deepEqual((rig.openRow(rig.others()[0]!).attachments ?? []).map((a) => a.name).sort(), [PASSPORT_NAME, RECEIPT_NAME].sort(), "with both files");
  } finally {
    rig.dispose();
  }
});

// Would catch: a cap at the limit alone, with no room for the stored body's header and chunk tags, which refuses a file
// the server itself took.
test("a file exactly at the server's per-file limit goes: the cap leaves room for its sealed overhead", async () => {
  const rig = await CopyRig.make();
  try {
    await unlockWithFileLimit(rig, PASSPORT.length);
    await clashSaved(rig);
    assert.equal(rig.others().length, 1, `the copy lands: ${rig.trail.join(" ")}`);
    assert.deepEqual((rig.openRow(rig.others()[0]!).attachments ?? []).map((a) => a.name).sort(), [PASSPORT_NAME, RECEIPT_NAME].sort(), "with both files");
  } finally {
    rig.dispose();
  }
});

// Would catch: a source over the server's per-file limit left waiting for good (downloaded again at every resync, while
// no upload of it could ever pass that same limit), or one that gives the copy up or leaves it out unsaid.
test("a source over the server's per-file limit counts as a file that did not open: the copy goes without it on the 3rd sync, and its line says so", async () => {
  const rig = await CopyRig.make();
  try {
    await unlockWithFileLimit(rig, RECEIPT.length); // the receipt is at the limit, the passport far over it
    await clashSaved(rig);
    assert.equal(rig.others().length, 0, `nothing lands on the save's sync: ${rig.trail.join(" ")}`);
    await rig.sync(1);
    assert.equal(rig.others().length, 0, "nor on the next");
    await rig.sync(1);
    const copies = rig.others();
    assert.equal(copies.length, 1, `the 3rd sync lands it: ${rig.trail.join(" ")}`);
    assert.deepEqual((rig.openRow(copies[0]!).attachments ?? []).map((a) => a.name), [RECEIPT_NAME], "without the passport");
    assert.deepEqual(copyNoticeLines((await status(rig)).copyNotices), [copyNoticeLine({ kind: "save", itemName: ITEM_NAME, fileNames: [], unopened: [PASSPORT_NAME] })], "said as a file that did not open");
  } finally {
    rig.dispose();
  }
});

const OTHER_SITE = "https://other.example";

/** The first put of a new item finds the server holding its id already, written by another device with a file whose
 *  download fails: the server applies the save and hands that version back, so the worker holds a copy that waits. */
function newItemClashes(rig: CopyRig): void {
  const inner = rig.made.server.override as (m: string, path: string, body: any, headers: any) => Response | null;
  let planted = false;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    const fresh = m === "POST" && path === "/api/v1/sync/push" ? ((body?.mutations ?? []) as Mutation[]).find((x) => x.op === "put" && x.baseItemRev === 0 && !rig.rows.some((w) => w.itemId === x.itemId)) : undefined;
    if (fresh !== undefined && !planted) {
      planted = true;
      const f = rig.file(fresh.itemId, RECEIPT_NAME, RECEIPT);
      rig.faulty.set(f.id, 500);
      rig.write(fresh.itemId, { type: "login", name: "written elsewhere", login: { username: "bob", password: ELSEWHERE_PW, uris: [OTHER_SITE] }, attachments: [f] });
    }
    return inner(m, path, body, headers);
  };
}

type Waits = { kind: string; itemName: string; inMemoryOnly: boolean };

// Would catch: a new login's save that answers with no copy outcome (the page told nothing of the other version's copy)
// or whose copy line names another item than the login it saved.
test("a new login's save says the copy line on its own result, with the saved login's name", async () => {
  const rig = await CopyRig.make();
  try {
    newItemClashes(rig);
    await rig.w.page({ type: "capturedCredential", username: "carol", password: "new-here" }, 5, OTHER_SITE);
    const offer = (await rig.w.page({ type: "pendingSave" }, 5, OTHER_SITE))?.pending;
    const answer = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, 5, OTHER_SITE);
    await settle(80);
    assert.equal(answer?.ok, true, `the save lands: ${JSON.stringify(answer)}`);
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "its own answer says the copy waits");
    assert.deepEqual(((await rig.w.popup({ type: "status" })) as { copiesWaiting?: Waits[] }).copiesWaiting, [{ kind: "save", itemName: "other.example", inMemoryOnly: false }], "named for the login it saved");
  } finally {
    rig.dispose();
  }
});

// Would catch: a new card's save that answers with no copy outcome, or whose copy line names another item than the card
// it saved.
test("a new card's save says the copy line on its own result, with the saved card's name", async () => {
  const rig = await CopyRig.make();
  try {
    newItemClashes(rig);
    rig.made.world.tabs.set(6, { id: 6, url: `${OTHER_SITE}/checkout`, active: true });
    await rig.w.page({ type: "captureCard", fields: { number: "4242424242424242", expMonth: "12", expYear: "2031", cardholderName: "CAROL C" } }, 6, OTHER_SITE);
    const answer = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, 6, OTHER_SITE);
    await settle(80);
    assert.equal(answer?.ok, true, `the save lands: ${JSON.stringify(answer)}`);
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "its own answer says the copy waits");
    assert.deepEqual(((await rig.w.popup({ type: "status" })) as { copiesWaiting?: Waits[] }).copiesWaiting, [{ kind: "save", itemName: "other.example", inMemoryOnly: false }], "named for the card it saved");
  } finally {
    rig.dispose();
  }
});

// Would catch: a card update whose own answer says nothing of the other version's copy, or whose copy line names the
// other version (the card as the other device renamed it) instead of the card this save updated.
test("a card update's save says the copy line on its own result, with the saved card's name", async () => {
  const rig = await CopyRig.make();
  try {
    const cardId = crypto.randomUUID();
    const card = { number: "4242424242424242", expMonth: "12", expYear: "2030", cardholderName: "CAROL C" };
    rig.write(cardId, { type: "card", name: "Travel card", card } as Doc, 1);
    await rig.sync(1);
    rig.made.world.tabs.set(6, { id: 6, url: `${OTHER_SITE}/checkout`, active: true });
    const caught = await rig.w.page({ type: "captureCard", fields: { ...card, expYear: "2031" } }, 6, OTHER_SITE);
    assert.equal(caught?.pending?.updatesItemId, cardId, `an update of the saved card: ${JSON.stringify(caught)}`);
    // Meanwhile another device renames the card and adds a file the server cannot hand out now: the update lands as a
    // conflict, and the other version waits as a copy.
    const f = rig.file(cardId, RECEIPT_NAME, RECEIPT);
    rig.faulty.set(f.id, 500);
    rig.write(cardId, { type: "card", name: "Travel card (renamed elsewhere)", card, attachments: [f] } as Doc);
    const answer = await rig.w.page({ type: "resolvePendingCardSave", action: "save" }, 6, OTHER_SITE);
    await settle(80);
    assert.equal(answer?.ok, true, `the update lands: ${JSON.stringify(answer)}`);
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "its own answer says the copy waits");
    assert.deepEqual(((await rig.w.popup({ type: "status" })) as { copiesWaiting?: Waits[] }).copiesWaiting, [{ kind: "save", itemName: "Travel card", inMemoryOnly: false }], "named for the card it saved, not the other version");
  } finally {
    rig.dispose();
  }
});

// Would catch, line kept: a load whose read began before the copy landed putting the copy's old job back beside its
// line, or its line back as the job it read (the copy sent again, its line dropped at rest).
// Would catch, line dismissed: that older read putting back the job it read once the copy landed and its line was
// dismissed, the records written and removed meanwhile not left as those writes left them: the copy waits again and is
// sent again.
for (const dismissed of [false, true]) {
  test(`a load whose read began before the copy landed${dismissed ? " and its line was dismissed" : ""} leaves the held records as those writes left them`, async () => {
    const rig = await CopyRig.make();
    try {
      const receipt = await clashSaved(rig, (r) => void rig.faulty.set(r.id, 500));
      assert.equal((await status(rig)).conflictCopiesWaiting, 1, "the copy waits for its receipt");
      await rig.restartWorker();
      // The new worker life's first load of the held records reads the store, and that read is held: it is older than
      // every write below.
      const read = holdNextTrustedRead(rig.made.world);
      let begun = false;
      void read.reached.then(() => (begun = true));
      const older = status(rig);
      await reached(() => begun, "a load of the held records began its read");
      // The receipt is no longer held for this account: the next run lands the copy without it and keeps its line.
      rig.faulty.delete(receipt.id);
      rig.withheld.add(receipt.id);
      await rig.sync(1);
      assert.equal(rig.others().length, 1, `the copy landed: ${rig.trail.join(" ")}`);
      const line = copyLeftOutLine("save", ITEM_NAME, [RECEIPT_NAME]);
      const said = await status(rig);
      assert.deepEqual(copyNoticeLines(said.copyNotices), [line], "its line is said");
      if (dismissed) await rig.w.popup({ type: "dismissCopyNotices", copyIds: said.copyNotices!.map((n) => n.copyId) });
      read.release();
      await older;
      await settle(80);
      const after = await status(rig);
      assert.equal(after.conflictCopiesWaiting, 0, "the older read takes the landed copy up nowhere");
      assert.deepEqual(copyNoticeLines(after.copyNotices), dismissed ? [] : [line], dismissed ? "a dismissed line stays dismissed" : "its line is still said, once");
      const names = heldNames(rig);
      if (dismissed) assert.deepEqual(names, [], "nothing of the copy is kept at rest");
      else assert.ok(names.length === 1 && (openHeld(rig, names[0]!) as { notice?: unknown } | null)?.notice !== undefined, `its line is kept at rest: ${names.join(" ")}`);
      await rig.sync(1);
      assert.equal(rig.copyPuts().length, 1, "its put went once");
      assert.equal(rig.others().length, 1, "one copy");
    } finally {
      rig.dispose();
    }
  });
}

// Would catch: a copy whose line the popup has shown and dismissed made again when the save's conflict answer reaches the
// worker once more after that copy left the session's items (deleted on another device): a second job held at rest and
// sent for that copy, and a line of it written again.
test("a dismissed copy line is never written again: the save's conflict answered again once the copy was deleted elsewhere holds, sends and says nothing", async () => {
  const rig = await CopyRig.make();
  try {
    answerSaveAgain(rig);
    await clashSaved(rig, (receipt) => void rig.withheld.add(receipt.id));
    const copy = rig.others()[0];
    assert.ok(copy !== undefined, `the copy landed without the receipt: ${rig.trail.join(" ")}`);
    let s = await status(rig);
    assert.deepEqual(copyNoticeLines(s.copyNotices), [copyLeftOutLine("save", ITEM_NAME, [RECEIPT_NAME])], "the file it left out is said");
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
    const listed = async (): Promise<string[]> => (((await rig.w.popup({ type: "allItems" })) as { items?: { itemId: string }[] }).items ?? []).map((i) => i.itemId);
    assert.ok((await listed()).includes(copy.itemId), "the copy is among this session's items");
    // Another device deletes the copy; the next pull takes it out of this session's items.
    copy.deleted = true;
    copy.rev = ++rig.acct.rev;
    await rig.sync(1);
    assert.ok(!(await listed()).includes(copy.itemId), "the next pull took the copy out of this session's items");
    const sent = rig.sent.length;
    assert.equal((await saveAgain(rig))?.ok, true, "the second save lands");
    await rig.sync(1);
    s = await status(rig);
    assert.deepEqual(s.copyNotices, [], "the dismissed line is not said again");
    assert.equal(s.conflictCopiesWaiting, 0, "nothing of that copy is held again");
    assert.deepEqual(heldNames(rig), [], "nor kept at rest");
    assert.deepEqual(rig.copyPuts(sent), [], "nor sent");
  } finally {
    rig.dispose();
  }
});
