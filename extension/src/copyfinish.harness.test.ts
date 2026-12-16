// node --test. The extension's last conflict-copy notices, through the real background.ts and the copy rig's server
// (testing/copyfilesrig.ts):
// - one copy that left out files for both reasons (a 403 file, and one that did not open on 3 syncs) lands once and is
//   said once in the popup with the joined line, which names both reasons; the page's toast never carries it;
// - the held copy's row does not open while this device holds the key of its vault: the copy is given up as unreadable,
//   said once with the given-up line's unreadable form, its record removed; with the key of that vault not held, it
//   waits.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc } from "./testing/copyfilesrig.ts";
import { adConflictCopy, conflictCopyKey, fromB64, open, seal, toB64 } from "./crypto.ts";
import { copyJoinedParts, copyNoticeLine, copyNoticeLines } from "./saveoffer.ts";
import * as T from "./copy.ts";
import type { CopyToast, CopyWaits } from "./messages.ts";

type Notice = { copyId: string; kind: "save" | "totp"; itemName: string; fileNames: (string | null)[]; unopened?: (string | null)[]; dropped?: "reader" | "gone" | "unreadable" };
type Status = { conflictCopiesWaiting?: number; copyNotices?: Notice[]; copiesWaiting?: CopyWaits[] };
type Answer = { ok: boolean; copyToast?: CopyToast };
type Held = { job?: { vaultId?: string; row: { vaultId: string; blob: string }; files: { openFails?: number }[] }; notice?: Notice };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const copyIdOf = (name: string): string => name.slice(name.lastIndexOf(":") + 1);
const heldKey = (rig: CopyRig): Uint8Array => conflictCopyKey(rig.acct.vaultKeys.get(rig.acct.personalVaultId));

/** The held record [name] opened with the account's own key, as the worker seals it; null where it does not open. */
function openHeld(rig: CopyRig, name: string): Held | null {
  try {
    return JSON.parse(new TextDecoder().decode(open(heldKey(rig), fromB64(rig.made.world.trusted().get(name) as string), adConflictCopy(rig.acct.userId, copyIdOf(name)))));
  } catch {
    return null;
  }
}

/** The held record [name] sealed again, as the worker seals it, after [edit] changed it. */
function rewriteHeld(rig: CopyRig, name: string, edit: (h: Held) => void): void {
  const h = openHeld(rig, name)!;
  edit(h);
  rig.made.world.trusted().set(name, toB64(seal(heldKey(rig), new TextEncoder().encode(JSON.stringify(h)), adConflictCopy(rig.acct.userId, copyIdOf(name)))));
}

/** [b64] with one byte changed: a sealed envelope that no longer opens. */
function spoiled(b64: string): string {
  const b = fromB64(b64).slice();
  b[30] = b[30]! ^ 0xff;
  return toB64(b);
}

/** A stored file body that downloads whole and does not open: one byte of its sealed chunk changed. */
function spoil(rig: CopyRig, id: string): void {
  const held = rig.files.get(id)!;
  const body = held.body.slice();
  body[40] = body[40]! ^ 0xff;
  rig.files.set(id, { ...held, body });
}

/** The clash: the other device adds the receipt and changes the text; [arm] sets the server's answers; a password
 *  captured here is saved from the older revision. Answers the save's own answer. */
async function clash(rig: CopyRig, arm: (receiptId: string) => void): Promise<Answer> {
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  const doc: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] };
  rig.write(rig.x, doc);
  arm(receipt.id);
  await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const answer = (await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE)) as Answer;
  await settle(80);
  return answer;
}

/** The one popup notice now, said once: its line is [line]; dismissed by the popup, it is gone, from memory and at rest. */
async function saidOnceThenGone(rig: CopyRig, line: string, why: string): Promise<void> {
  const s = await status(rig);
  assert.equal(s.copyNotices?.length, 1, `${why}: one notice: ${JSON.stringify(s.copyNotices)}`);
  assert.deepEqual(copyNoticeLines(s.copyNotices), [line], `${why}: its line`);
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
  assert.deepEqual((await status(rig)).copyNotices, [], `${why}: said once`);
  await rig.sync(1);
  assert.deepEqual((await status(rig)).copyNotices, [], `${why}: and never again`);
  assert.deepEqual(heldNames(rig), [], `${why}: nothing of it stays at rest`);
}

test("the joined line's extension forms, byte for byte: every name known, not every name known, a blank item name", () => {
  const n = (itemName: string, fileNames: (string | null)[], unopened: (string | null)[]) => copyNoticeLine({ kind: "save", itemName, fileNames, unopened });
  assert.equal(n(ITEM_NAME, ["a.pdf"], ["b.png"]), "The copy of the change made elsewhere to “shop” is saved, but 2 attached files were left out. The server no longer holds “a.pdf” for you, and andvari couldn't open “b.png”.");
  assert.equal(n(ITEM_NAME, ["a.pdf", "c.txt"], ["b.png", "d.doc", "e.jpg"]), "The copy of the change made elsewhere to “shop” is saved, but 5 attached files were left out. The server no longer holds “a.pdf” and “c.txt” for you, and andvari couldn't open “b.png”, “d.doc” and “e.jpg”.");
  assert.equal(n(ITEM_NAME, [null], ["b.png"]), "The copy of the change made elsewhere to “shop” is saved, but 2 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.");
  assert.equal(n(ITEM_NAME, ["a.pdf"], [" "]), n(ITEM_NAME, [null], ["b.png"]));
  // A blank item name: the blank form, which names no file either (the form a toast would carry, if one ever did).
  assert.equal(n("", ["a.pdf"], ["b.png"]), "A copy of a change made elsewhere is saved, but 2 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.");
  assert.equal(n(" ", [null, "x"], [null]), "A copy of a change made elsewhere is saved, but 3 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.");
  // The names are slots, never markup.
  const parts = copyJoinedParts(ITEM_NAME, ["a.pdf"], ["b.png"]);
  assert.deepEqual(parts.filter((p) => p.hl).map((p) => p.text), ["“shop”", "2", "“a.pdf”", "“b.png”"]);
});

test("the joined line: a copy that leaves out a 403 file and one that does not open lands once and is said once in the popup, never on the toast", async () => {
  const rig = await CopyRig.make();
  try {
    const answer = await clash(rig, (id) => {
      rig.withheld.add(id);
      spoil(rig, rig.passport!.id);
    });
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "the save's toast: the copy waits, never the joined line");
    assert.deepEqual((await status(rig)).copyNotices, [], "nothing said while it waits");
    await rig.sync(2);
    const copies = rig.others();
    assert.equal(copies.length, 1, `landed once, on the 3rd sync: ${rig.trail.join(" ")}`);
    assert.deepEqual(rig.openRow(copies[0]!).attachments ?? [], [], "without either file");
    const line = T.COPY_JOINED.replace("{0}", ITEM_NAME).replace("{1}", "2").replace("{2}", `“${RECEIPT_NAME}”`).replace("{3}", `“${PASSPORT_NAME}”`);
    await saidOnceThenGone(rig, line, "the joined line");
    assert.equal(rig.others().length, 1, "and the copy is never sent again");
  } finally {
    rig.dispose();
  }
});

test("the held row does not open while the key of its vault is held: given up as unreadable, said once with the item's name, its record removed", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal((await status(rig)).conflictCopiesWaiting, 1, "held");
    const name = heldNames(rig)[0]!;
    rewriteHeld(rig, name, (h) => (h.job!.row.blob = spoiled(h.job!.row.blob)));
    await rig.restartWorker();
    await rig.sync(1);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.deepEqual(s.copiesWaiting, [], "the waiting line is said no more");
    const rec = openHeld(rig, name);
    assert.equal(rec?.job, undefined, "the record of the copy is removed from the store");
    assert.equal(rec?.notice?.dropped, "unreadable");
    await saidOnceThenGone(rig, T.COPY_DROPPED_READER.replace("{0}", ITEM_NAME), "the given-up line, unreadable row");
    assert.equal(rig.others().length, 0, "and nothing is sent");
  } finally {
    rig.dispose();
  }
});

test("a loaded record whose row names another vault than its job's is given up as unreadable, and nothing is sent", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    const name = heldNames(rig)[0]!;
    rewriteHeld(rig, name, (h) => (h.job!.row.vaultId = crypto.randomUUID()));
    await rig.restartWorker();
    await rig.sync(2);
    const s = await status(rig);
    const unreadable = copyNoticeLine({ kind: "save", itemName: "", fileNames: [], dropped: "unreadable" })!;
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.deepEqual(copyNoticeLines(s.copyNotices), [unreadable], "the unreadable give-up line that records unreadable at load take");
    assert.equal(openHeld(rig, name)?.job, undefined, "the record of the copy is removed");
    assert.equal(rig.others().length, 0, "nothing sent");
    await saidOnceThenGone(rig, unreadable, "a row naming another vault");
  } finally {
    rig.dispose();
  }
});

// Would catch a copy whose vault this device holds no key for given up, said, or sent: it waits for the key.
test("the job and its row name the same vault, one whose key this device does not hold: the copy waits, unsaid, its record kept, nothing sent", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    const name = heldNames(rig)[0]!;
    const v = crypto.randomUUID();
    rewriteHeld(rig, name, (h) => {
      h.job!.vaultId = v;
      h.job!.row.vaultId = v;
    });
    // Runs with no pull's list of granted vaults (a new worker life, then an unlock): the vault is not judged gone here.
    await rig.restartWorker();
    await rig.w.popup({ type: "lock" });
    assert.equal((await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password }))?.ok, true);
    await settle(120);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "still waiting");
    assert.deepEqual(s.copyNotices, [], "no line");
    assert.ok(openHeld(rig, name)?.job !== undefined, "its version still held");
    assert.equal(rig.others().length, 0, "nothing sent");
  } finally {
    rig.dispose();
  }
});
