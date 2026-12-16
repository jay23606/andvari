// node --test. When a held conflict copy of a version with files cannot be sent as it is, through the real background.ts
// and the copy rig's server (testing/copyfilesrig.ts):
// - a source file that downloads but does not open waits, and after it has not opened on 3 separate syncs (the count is
//   kept in the sealed record, so it outlives the worker) the copy lands without it, said once in the popup with the
//   line that says andvari couldn't open the file, never with the line that says the server no longer holds it, and
//   never on the page's toast;
// - a copy that left out a file for each reason lands once and is said once in the popup in one joined notice (both
//   reasons in one line), its notice kept until a dismiss removes it;
// - a copy no save can land is given up and its record removed, said once in the popup with the line that says andvari
//   couldn't save the copy: the vault is now reader-only for this account, or no longer open to it, or the held record
//   no longer opens under the account key;
// - a lock (the vault key gone) keeps the copy waiting, unsaid.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc } from "./testing/copyfilesrig.ts";
import { adConflictCopy, conflictCopyKey, fromB64, open, seal, toB64 } from "./crypto.ts";
import { copyLeftOutLine, copyNoticeLine, copyNoticeLines, copyToastLine } from "./saveoffer.ts";
import * as T from "./copy.ts";
import type { CopyToast, CopyWaits } from "./messages.ts";

type Notice = { copyId: string; kind: "save" | "totp"; itemName: string; fileNames: (string | null)[]; unopened?: (string | null)[]; dropped?: "reader" | "gone" | "unreadable" };
type Status = { conflictCopiesWaiting?: number; copyNotices?: Notice[]; copiesWaiting?: CopyWaits[] };
type Answer = { ok: boolean; copyToast?: CopyToast };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));

/** The held record [name] opened with the account's own key, as the worker seals it; null where it does not open. */
function openHeld(rig: CopyRig, name: string): { job?: { files: { openFails?: number }[] }; notice?: Notice } | null {
  const copyId = name.slice(name.lastIndexOf(":") + 1);
  const key = conflictCopyKey(rig.acct.vaultKeys.get(rig.acct.personalVaultId));
  try {
    return JSON.parse(new TextDecoder().decode(open(key, fromB64(rig.made.world.trusted().get(name) as string), adConflictCopy(rig.acct.userId, copyId))));
  } catch {
    return null;
  }
}

/** A stored file body that downloads whole and does not open: one byte of its sealed chunk changed. */
function spoil(rig: CopyRig, id: string): void {
  const held = rig.files.get(id)!;
  const body = held.body.slice();
  body[40] = body[40]! ^ 0xff;
  rig.files.set(id, { ...held, body });
}

/** The clash: the other device adds the receipt and changes the text; [arm] sets the server's answers; a password
 *  captured here is saved from the older revision. Answers the save's own answer and the receipt. */
async function clash(rig: CopyRig, arm: (receiptId: string) => void): Promise<{ answer: Answer; receiptId: string }> {
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  const doc: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] };
  rig.write(rig.x, doc);
  arm(receipt.id);
  await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const answer = (await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE)) as Answer;
  await settle(80);
  return { answer, receiptId: receipt.id };
}

/** A signed-in worker whose login "shop" (with PASSPORT) lives in a shared vault this account writes in, with the copy
 *  rig's server rules; the rig's vault is that shared vault. */
async function sharedRig(): Promise<{ rig: CopyRig; v: string }> {
  const rig = new CopyRig();
  let v = "";
  rig.made = await signedInWorld({
    setup: ({ acct }: any) => {
      rig.acct = acct;
      v = acct.addSharedVault({ role: "writer" });
      rig.vaultId = v;
      rig.vk = acct.vaultKeys.get(v);
      rig.rows = acct.items;
      rig.x = crypto.randomUUID();
      rig.passport = rig.file(rig.x, PASSPORT_NAME, PASSPORT);
      rig.write(rig.x, { type: "login", name: ITEM_NAME, login: { username: "alice", password: "shop-before", uris: [SITE] }, attachments: [rig.passport] }, 1);
    },
  });
  rig.w = rig.made.w;
  const r = rig as any;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    if (m !== "POST" || path !== "/api/v1/sync/push") return null;
    if (rig.made.server.account(headers?.authorization) === null) return null;
    return r.push(body.mutations);
  };
  r.wrapFetch();
  await settle(80);
  return { rig, v };
}

/** The one popup notice now, said once: its line is [line]; dismissed by the popup, it is gone, from memory and at rest. */
async function saidOnceThenGone(rig: CopyRig, line: string, why: string): Promise<void> {
  const s = await status(rig);
  assert.equal(s.copyNotices?.length, 1, `${why}: one notice: ${JSON.stringify(s.copyNotices)}`);
  assert.deepEqual(copyNoticeLines(s.copyNotices), [line], `${why}: its line`);
  assert.equal((await status(rig)).copyNotices?.length, 1, `${why}: kept until the popup has shown it`);
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
  assert.deepEqual((await status(rig)).copyNotices, [], `${why}: said once`);
  await rig.sync(1);
  assert.deepEqual((await status(rig)).copyNotices, [], `${why}: and never again`);
  assert.deepEqual(heldNames(rig), [], `${why}: nothing of it stays at rest`);
}

test("the not-opened line: a file that downloads but does not open waits, its count kept sealed across a worker restart; on the 3rd sync the copy lands without it, said once in the popup", async () => {
  const rig = await CopyRig.make();
  try {
    const { answer } = await clash(rig, (id) => spoil(rig, id));
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "the save's toast: the copy waits (the stored-copy line), never the not-opened line");
    assert.equal(rig.others().length, 0, "not sent after one sync");
    assert.equal(heldNames(rig).length, 1);
    assert.equal(openHeld(rig, heldNames(rig)[0]!)?.job?.files.find((f) => (f.openFails ?? 0) > 0)?.openFails, 1, "the count is in the sealed record");
    await rig.sync(1);
    assert.equal(rig.others().length, 0, "nor after two");
    assert.equal((await status(rig)).conflictCopiesWaiting, 1, "it is said to wait");
    assert.deepEqual((await status(rig)).copyNotices, [], "and nothing else is said");
    assert.equal(openHeld(rig, heldNames(rig)[0]!)?.job?.files.find((f) => (f.openFails ?? 0) > 0)?.openFails, 2);
    await rig.restartWorker();
    await rig.sync(1);
    const copies = rig.others();
    assert.equal(copies.length, 1, `the 3rd sync lands it: ${rig.trail.join(" ")}`);
    const doc = rig.openRow(copies[0]!);
    assert.ok(rig.carriesLosingText(doc), "the copy carries the other version");
    assert.deepEqual((doc.attachments ?? []).map((a) => a.name), [PASSPORT_NAME], "without the file that did not open");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0);
    assert.deepEqual(s.copiesWaiting, []);
    const line = T.COPY_UNOPENED_ONE.replace("{0}", ITEM_NAME).replace("{1}", RECEIPT_NAME);
    assert.ok(!line.includes("no longer holds") && line !== copyLeftOutLine("save", ITEM_NAME, [RECEIPT_NAME]), "never the words that say the server no longer holds the file");
    await saidOnceThenGone(rig, line, "the not-opened line");
  } finally {
    rig.dispose();
  }
});

test("the not-opened line's forms: one file named or not, several with every name or not, and a blank item name", () => {
  const n = (itemName: string, unopened: (string | null)[]) => copyNoticeLine({ kind: "save", itemName, fileNames: [], unopened });
  assert.equal(n(ITEM_NAME, ["a.pdf"]), "The copy of the change made elsewhere to “shop” is saved, but its attached file “a.pdf” was left out: andvari couldn't open it.");
  assert.equal(n(ITEM_NAME, [null]), "The copy of the change made elsewhere to “shop” is saved, but 1 attached file was left out: andvari couldn't open it.");
  assert.equal(n(ITEM_NAME, ["a.pdf", "b.png", "c.txt"]), "The copy of the change made elsewhere to “shop” is saved, but 3 attached files were left out because andvari couldn't open them: “a.pdf”, “b.png” and “c.txt”.");
  assert.equal(n(ITEM_NAME, ["a.pdf", null]), "The copy of the change made elsewhere to “shop” is saved, but 2 attached files were left out: andvari couldn't open them.");
  assert.equal(n("", ["a.pdf"]), "A copy of a change made elsewhere is saved, but its attached file “a.pdf” was left out: andvari couldn't open it.");
  assert.equal(n(" ", [null, null]), "A copy of a change made elsewhere is saved, but 2 attached files were left out: andvari couldn't open them.");
});

test("the given-up line's forms: reader-only or unreadable with the history pointer, vault gone without it, and the blank item name forms", () => {
  const n = (itemName: string, dropped: "reader" | "gone" | "unreadable") => copyNoticeLine({ kind: "save", itemName, fileNames: [], dropped });
  assert.equal(n(ITEM_NAME, "reader"), "andvari couldn't save the copy of the change made elsewhere to “shop”. That change is still in the item's history in the web vault and the andvari apps.");
  assert.equal(n(ITEM_NAME, "unreadable"), n(ITEM_NAME, "reader"));
  assert.equal(n(ITEM_NAME, "gone"), "andvari couldn't save the copy of the change made elsewhere to “shop”: you no longer have access to the vault it was in.");
  assert.equal(n("", "unreadable"), "andvari couldn't save a copy of a change made elsewhere. That change is still in its item's history in the web vault and the andvari apps.");
  assert.equal(n("", "gone"), "andvari couldn't save a copy of a change made elsewhere: you no longer have access to the vault it was in.");
  // The page's toast is told only of a save's own copy (the left-out, the stored-copy and the memory-only lines): it has
  // no state for these.
  assert.ok(!copyToastLine({ state: "waits", inMemoryOnly: false }).includes("couldn't"));
});

test("a copy that leaves out a file for each reason (403, and one that does not open) lands once and says one joined notice once; a dismiss removes its notice", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => {
      rig.withheld.add(id);
      spoil(rig, rig.passport!.id);
    });
    await rig.sync(2);
    const copies = rig.others();
    assert.equal(copies.length, 1, `landed once, on the 3rd sync: ${rig.trail.join(" ")}`);
    assert.deepEqual(rig.openRow(copies[0]!).attachments ?? [], [], "without either file");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0);
    assert.deepEqual(copyNoticeLines(s.copyNotices), [`The copy of the change made elsewhere to “shop” is saved, but 2 attached files were left out. The server no longer holds “${RECEIPT_NAME}” for you, and andvari couldn't open “${PASSPORT_NAME}”.`]);
    assert.equal(heldNames(rig).length, 1, "its notice is kept at rest");
    const kept = openHeld(rig, heldNames(rig)[0]!);
    assert.deepEqual(kept?.notice?.fileNames, [RECEIPT_NAME], "with the file the server no longer holds");
    assert.deepEqual(kept?.notice?.unopened, [PASSPORT_NAME], "and the one that would not open");
    assert.equal(kept?.job, undefined, "and no version");
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: [kept!.notice!.copyId] });
    assert.deepEqual(heldNames(rig), [], "a dismiss removes it: said once");
    await rig.sync(1);
    assert.equal(rig.others().length, 1, "and the copy is never sent again");
  } finally {
    rig.dispose();
  }
});

test("a lock (the vault key gone) keeps the copy waiting, unsaid; the next unlock keeps trying", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    await rig.w.popup({ type: "lock" });
    assert.equal(heldNames(rig).length, 1, "kept at rest");
    assert.equal((await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password }))?.ok, true);
    await settle(120);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "still waiting");
    assert.deepEqual(s.copyNotices, [], "no line");
    assert.ok(openHeld(rig, heldNames(rig)[0]!)?.job !== undefined, "its version still held");
  } finally {
    rig.dispose();
  }
});

test("given up, reader-only: the shared vault turns reader-only for this account; the copy is given up, its record removed, said once", async () => {
  const { rig, v } = await sharedRig();
  try {
    const { answer } = await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal(answer.ok, true, JSON.stringify(answer));
    assert.equal((await status(rig)).conflictCopiesWaiting, 1, "held");
    const name = heldNames(rig)[0]!;
    assert.ok(openHeld(rig, name)?.job !== undefined);
    rig.acct.addLogEntry(v, "role", "reader");
    await rig.sync(2);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.deepEqual(s.copiesWaiting, [], "the waiting line is said no more");
    const rec = openHeld(rig, name);
    assert.equal(rec?.job, undefined, "the record of the copy is removed from the store");
    assert.ok(!String(rig.made.world.trusted().get(name)).includes(ELSEWHERE_PW));
    rig.lift();
    await saidOnceThenGone(rig, T.COPY_DROPPED_READER.replace("{0}", ITEM_NAME), "the given-up line, reader-only");
    assert.equal(rig.others().length, 0, "and nothing is sent");
  } finally {
    rig.dispose();
  }
});

test("given up, vault gone: the pull no longer grants the shared vault; the copy is given up, its record removed, said once, with no pointer", async () => {
  const { rig, v } = await sharedRig();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal((await status(rig)).conflictCopiesWaiting, 1, "held");
    const name = heldNames(rig)[0]!;
    rig.acct.grants = rig.acct.grants.filter((g: { vaultId: string }) => g.vaultId !== v);
    rig.acct.vaultKeys.delete(v);
    await rig.sync(1);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.equal(openHeld(rig, name)?.job, undefined, "the record of the copy is removed from the store");
    await saidOnceThenGone(rig, T.COPY_DROPPED_GONE.replace("{0}", ITEM_NAME), "the given-up line, vault gone");
  } finally {
    rig.dispose();
  }
});

test("given up, unreadable: a held record that no longer opens under the account key is removed and said once, with no item name", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    const name = heldNames(rig)[0]!;
    const copyId = name.slice(name.lastIndexOf(":") + 1);
    // The record sealed under another key: it no longer opens under this account's.
    rig.made.world.trusted().set(name, toB64(seal(crypto.getRandomValues(new Uint8Array(32)), new TextEncoder().encode("{}"), adConflictCopy(rig.acct.userId, copyId))));
    await rig.restartWorker();
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "nothing waits");
    assert.equal(openHeld(rig, name)?.notice?.dropped, "unreadable", "the record is replaced by the line still to say");
    await saidOnceThenGone(rig, "andvari couldn't save a copy of a change made elsewhere. That change is still in its item's history in the web vault and the andvari apps.", "the given-up line, unreadable");
  } finally {
    rig.dispose();
  }
});
