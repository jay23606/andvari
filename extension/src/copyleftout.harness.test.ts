// node --test. The extension's held conflict copy of a version with files, through the real background.ts and the
// copy rig's server (testing/copyfilesrig.ts): the left-out line (the copy is kept, but a file was left out because the
// server no longer holds it) on the save's own answer (the in-page toast, the one-time code add) only when the copy itself landed with a file left out because the server no longer holds it; never for a
// copy that waits; and what keeps or clears a held copy (a lock keeps it, the next unlock sends it; a sign-out clears it).
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB } from "./testing/copyfilesrig.ts";
import { copyLeftOutLine, copyNoticeLines, copyToastLine, copyWaitsLine } from "./saveoffer.ts";
import { COPY_LEFT_OUT_BLANK, COPY_LEFT_OUT_NAMED, COPY_LEFT_OUT_ONE_UNNAMED, COPY_WAITS, COPY_WAITS_MEMORY_ONLY, COPY_WAITS_MEMORY_ONLY_POINTER } from "./copy.ts";
import type { CopyToast, CopyWaits } from "./messages.ts";

type Answer = { ok: boolean; copyToast?: CopyToast; copyLeftOut?: { kind: string; itemName: string; fileNames: (string | null)[] }; copyWaits?: CopyWaits };

/** What a page gets back from its save, and what its toast shows, carries no item name and no file name. */
function noNameReachesThePage(a: Answer): void {
  const said = JSON.stringify(a) + (a.copyToast === undefined ? "" : copyToastLine(a.copyToast));
  for (const name of [ITEM_NAME, RECEIPT_NAME, "passport-scan.pdf"]) assert.ok(!said.includes(name), `the page never gets “${name}”: ${said}`);
}

/** The rig's clash (CopyRig.playClash), keeping the save's own answer: the other device adds a file and changes the
 *  text, [arm] sets the server's refusals, then a password captured here is saved from the older revision. */
async function clash(rig: CopyRig, arm: (receiptId: string) => void): Promise<Answer> {
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  rig.write(rig.x, { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] });
  arm(receipt.id);
  await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const answer = (await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE)) as Answer;
  await settle(80);
  return answer;
}

const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
const status = async (rig: CopyRig) =>
  (await rig.w.popup({ type: "status" })) as { conflictCopiesWaiting?: number; copyNotices?: { copyId: string; kind: "save" | "totp"; itemName: string; fileNames: (string | null)[] }[]; copiesWaiting?: CopyWaits[]; heldInMemoryOnly?: boolean };

test("the left-out line on the save's answer: the copy landed with the receipt left out (403 no_grant); the line names the item and the file", async () => {
  const rig = await CopyRig.make();
  try {
    const a = await clash(rig, (id) => void rig.withheld.add(id));
    assert.equal(a.ok, true);
    assert.deepEqual(a.copyToast, { state: "leftOut", count: 1 }, "the page is told the count only");
    noNameReachesThePage(a);
    assert.equal(copyToastLine(a.copyToast!), COPY_LEFT_OUT_ONE_UNNAMED.replace(COPY_LEFT_OUT_NAMED, COPY_LEFT_OUT_BLANK), "the toast: ONE, no file name, ITEM NAME BLANK");
    assert.equal(rig.others().length, 1, "the copy landed");
    assert.equal(heldNames(rig).length, 1, "only the notice is kept, sealed, until the popup has shown it");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0);
    assert.equal(s.copyNotices?.length, 1);
    assert.equal(copyNoticeLines(s.copyNotices)[0], copyLeftOutLine("save", ITEM_NAME, [RECEIPT_NAME]), "the popup: the named form");
    assert.ok(copyNoticeLines(s.copyNotices)[0]!.includes(`“${ITEM_NAME}”`) && copyNoticeLines(s.copyNotices)[0]!.includes(`“${RECEIPT_NAME}”`));
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
    assert.deepEqual((await status(rig)).copyNotices, [], "said once: dismissed, it is gone");
    assert.deepEqual(heldNames(rig), [], "and nothing of it stays at rest");
  } finally {
    rig.dispose();
  }
});

test("a copy that waits (a fault, or its own put refused) never shows the left-out line, and the copy that later lands with every file says nothing", async () => {
  for (const arm of ["500", "refused put"]) {
    const rig = await CopyRig.make();
    try {
      const a = await clash(rig, (id) => {
        if (arm === "500") rig.faulty.set(id, 500);
        else rig.refuseRow = (m) => (m.op === "put" && m.itemId !== rig.x ? "quota_exceeded" : null);
      });
      assert.equal(a.ok, true, `${arm}: the save itself landed`);
      assert.deepEqual(a.copyToast, { state: "waits", inMemoryOnly: false }, `${arm}: no left-out line for a copy that waits: it waits, in the store`);
      noNameReachesThePage(a);
      assert.equal(copyToastLine(a.copyToast!), COPY_WAITS.replace(COPY_LEFT_OUT_NAMED, COPY_LEFT_OUT_BLANK), `${arm}: the toast: the stored-copy line, naming no item`);
      const s = await status(rig);
      assert.equal(s.conflictCopiesWaiting, 1, `${arm}: the copy is said to wait`);
      assert.deepEqual(s.copyNotices, [], `${arm}: and no left-out line`);
      assert.equal(s.heldInMemoryOnly, false, `${arm}: held at rest, not in memory only`);
      assert.deepEqual(s.copiesWaiting?.map(copyWaitsLine), [COPY_WAITS.replace("{0}", ITEM_NAME)], `${arm}: the popup: the stored-copy line, named, never the memory-only line`);
      assert.equal(heldNames(rig).length, 1, `${arm}: held sealed at rest`);
      const sealed = rig.made.world.trusted().get(heldNames(rig)[0]) as string;
      assert.ok(typeof sealed === "string" && !sealed.includes(ELSEWHERE_PW) && !sealed.includes(RECEIPT_NAME) && !sealed.includes(ITEM_NAME), `${arm}: never plaintext at rest`);
      rig.lift();
      await rig.sync(2);
      assert.equal(rig.others().length, 1, `${arm}: lands after the lift`);
      const after = await status(rig);
      assert.equal(after.conflictCopiesWaiting, 0);
      assert.deepEqual(after.copiesWaiting, [], `${arm}: landed: the waiting line is said no more`);
      assert.deepEqual(after.copyNotices, [], `${arm}: landed with every file: nothing said`);
      assert.deepEqual(heldNames(rig), [], `${arm}: nothing left at rest`);
    } finally {
      rig.dispose();
    }
  }
});

test("a lock keeps a held copy sealed at rest and the next unlock sends it; a sign-out clears it", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal(heldNames(rig).length, 1);
    await rig.w.popup({ type: "lock" });
    assert.equal(heldNames(rig).length, 1, "a lock keeps it");
    rig.lift();
    const u = await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password });
    assert.equal(u?.ok, true);
    // The unlock's run goes on after its answer: wait for it to end (bounded).
    for (let i = 0; i < 20 && heldNames(rig).length > 0; i++) await settle(60);
    assert.equal(rig.others().length, 1, "the unlock sent it");
    assert.deepEqual(heldNames(rig), []);
  } finally {
    rig.dispose();
  }
  const rig2 = await CopyRig.make();
  try {
    await clash(rig2, (id) => void rig2.faulty.set(id, 500));
    assert.equal(heldNames(rig2).length, 1);
    await rig2.w.popup({ type: "signOut" });
    assert.deepEqual(heldNames(rig2), [], "a sign-out clears it");
  } finally {
    rig2.dispose();
  }
});

test("the left-out line on the one-time code add: One-time code added. form, and the popup's notice is dismissed by the popup", async () => {
  const rig = await CopyRig.make();
  try {
    const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
    rig.write(rig.x, { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] });
    rig.withheld.add(receipt.id);
    const r = (await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: "JBSWY3DPEHPK3PXP" })) as Answer & { copyLeftOut?: { copyId: string } };
    await settle(80);
    assert.equal(r.ok, true, JSON.stringify(r));
    assert.equal(r.copyLeftOut?.kind, "totp");
    assert.equal(copyLeftOutLine("totp", r.copyLeftOut!.itemName, r.copyLeftOut!.fileNames), copyLeftOutLine("totp", ITEM_NAME, [RECEIPT_NAME]));
    await rig.w.popup({ type: "dismissCopyNotices", copyIds: [r.copyLeftOut!.copyId] });
    assert.deepEqual((await status(rig)).copyNotices, []);
  } finally {
    rig.dispose();
  }
});

test("a copy the store cannot keep is held in memory only and marked so: the toast says the memory-only line with no name and no pointer, the popup says it named with its pointer, never the stored-copy line", async () => {
  const rig = await CopyRig.make();
  try {
    const world = rig.made.world as unknown as { idbFault?: (name: string, op: string, key: unknown) => boolean };
    world.idbFault = (name, op, key) => name === "andvari-trusted" && op === "put" && String(key).includes("conflictCopy:");
    const a = await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal(a.ok, true);
    assert.deepEqual(a.copyToast, { state: "waits", inMemoryOnly: true });
    noNameReachesThePage(a);
    const toast = copyToastLine(a.copyToast!);
    assert.equal(toast, COPY_WAITS_MEMORY_ONLY.replace(COPY_LEFT_OUT_NAMED, COPY_LEFT_OUT_BLANK), "the toast: the memory-only line, naming no item");
    assert.ok(!toast.includes(COPY_WAITS_MEMORY_ONLY_POINTER.slice(0, 30)), "and never the pointer");
    assert.deepEqual(heldNames(rig), [], "nothing at rest");
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1);
    assert.equal(s.heldInMemoryOnly, true, "marked as held in memory only");
    const popupLine = s.copiesWaiting!.map(copyWaitsLine)[0]!;
    assert.equal(popupLine, `${COPY_WAITS_MEMORY_ONLY.replace("{0}", ITEM_NAME)} ${COPY_WAITS_MEMORY_ONLY_POINTER.replace("{0}", ITEM_NAME)}`, "the popup: the memory-only line, named, with its pointer");
    assert.ok(!popupLine.includes("holding it in this browser"), "never the stored-copy line then");
    world.idbFault = undefined;
    rig.lift();
    await rig.sync(2);
    assert.equal(rig.others().length, 1, "still sent in this worker life");
    const after = await status(rig);
    assert.equal(after.heldInMemoryOnly, false);
    assert.deepEqual(after.copiesWaiting, []);
  } finally {
    rig.dispose();
  }
});

test("a one-time code add whose copy waits says the stored-copy line in the popup, named, with One-time code added.", async () => {
  const rig = await CopyRig.make();
  try {
    const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
    rig.write(rig.x, { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] });
    rig.faulty.set(receipt.id, 500);
    const r = (await rig.w.popup({ type: "setTotp", itemId: rig.x, totp: "JBSWY3DPEHPK3PXP" })) as Answer;
    await settle(80);
    assert.equal(r.ok, true, JSON.stringify(r));
    assert.equal(r.copyLeftOut, undefined);
    assert.deepEqual(r.copyWaits, { kind: "totp", itemName: ITEM_NAME, inMemoryOnly: false });
    assert.equal(copyWaitsLine(r.copyWaits!), COPY_WAITS.replace("Saved.", "One-time code added.").replace("{0}", ITEM_NAME));
  } finally {
    rig.dispose();
  }
});

test("forgetting the earlier account on this device removes its held conflict copies too", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    assert.equal(heldNames(rig).length, 1);
    await rig.w.popup({ type: "lock" });
    assert.equal(heldNames(rig).length, 1, "a lock keeps it");
    const server = rig.made.server as unknown as { accounts: unknown[]; addAccount: (a: { email: string; password: string }) => unknown };
    server.accounts.length = 0; // the account deleted, and made again under the same address
    server.addAccount({ email: rig.acct.email, password: rig.acct.password });
    assert.equal((await rig.w.popup({ type: "unlock", email: rig.acct.email, password: rig.acct.password })).code, "remade_account");
    assert.deepEqual(await rig.w.popup({ type: "forgetEarlierAccount", email: rig.acct.email }), { ok: true });
    assert.deepEqual(heldNames(rig), [], "its held copy goes with it");
  } finally {
    rig.dispose();
  }
});

test("the kept versions go out by no message: a page's frame and the popup both get no document", async () => {
  const rig = await CopyRig.make();
  try {
    await clash(rig, (id) => void rig.faulty.set(id, 500));
    const fromPage = await rig.w.page({ type: "conflictCopiesKept" }, TAB, SITE);
    assert.ok(fromPage?.docs === undefined, `a page gets no document: ${JSON.stringify(fromPage)}`);
    const fromPopup = await rig.w.popup({ type: "conflictCopiesKept" });
    assert.ok(fromPopup?.docs === undefined, `the popup gets no document: ${JSON.stringify(fromPopup)}`);
    assert.equal((await rig.w.keptCopyDocs()).length, 1, "the version is still held, reached only through the harness");
  } finally {
    rig.dispose();
  }
});
