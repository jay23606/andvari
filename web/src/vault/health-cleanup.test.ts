// The health screen's clean-up of duplicates, worked inside the store: "not duplicates" (and its undo) written on each
// member with every other field kept, the Merge button's own plan made inside the store, and the breach check leaving a
// failed range's passwords out. The screen is handed counts or a refusal, never a member.
import { beforeAll, describe, expect, it } from "vitest";
import type { ItemDoc } from "../api/types";
import { initSodium } from "../crypto/sodium";
import { clusterSignature, duplicateClusters, planDismiss } from "../ui/duplicates";
import { openAskGrace } from "./askanswer.testkit";
import { ASK_CANARY, type AskTab, type AskRigData, makeVault, openTab, sha1UpperHex } from "./askgate.testkit";

/** A login saved in the rig's vault: its id. */
async function addLogin(t: AskTab, v: AskRigData, name: string, pw: string, uris: string[]): Promise<string> {
  const before = new Set(t.store.list().map((it) => it.itemId));
  const doc: ItemDoc = { type: "login", name, login: { username: "robin", password: pw, uris } };
  await t.store.save(null, doc, [], undefined, v.vaultId);
  const id = t.store.list().find((it) => !before.has(it.itemId))?.itemId;
  if (id === undefined) throw new Error("the rig: the new login is listed");
  return id;
}

beforeAll(async () => {
  await initSodium();
});

describe("not duplicates, inside the store", () => {
  it("is written on each member with every other field kept, answers a count, and its undo takes it off", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    const dup = await addLogin(t, v, "Bank", ASK_CANARY.PASSWORD, ["https://bank.test"]);
    const ids = [v.loginId, dup];
    expect(await t.store.dismissDuplicates(ids, false)).toEqual({ kind: "dismissed", written: 2 });
    for (const id of ids) expect(t.store.get(id)?.doc.dupeAck).toBe(clusterSignature(ids));
    await openAskGrace(t.store);
    const kept = t.store.openItem(v.loginId)?.doc;
    expect(kept?.login?.password).toBe(ASK_CANARY.PASSWORD);
    expect(kept?.login?.totp).toBe(ASK_CANARY.TOTP);
    expect(kept?.notes).toBe(ASK_CANARY.NOTES);
    expect(kept?.attachments?.length).toBe(1);
    expect(await t.store.dismissDuplicates(ids, true)).toEqual({ kind: "dismissed", written: 2 });
    for (const id of ids) expect(t.store.get(id)?.doc.dupeAck).toBeUndefined();
  });

  it("refuses with the fixed sentence when a member is no longer held, and writes nothing", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    const fixed = planDismiss([], ["gone"], "gone", () => null).dismissRefusal;
    expect(await t.store.dismissDuplicates([v.loginId, "gone"], false)).toEqual({ kind: "refused", refusal: fixed });
    expect(t.store.get(v.loginId)?.doc.dupeAck).toBeUndefined();
  });
});

describe("the Merge button's plan, inside the store", () => {
  it("keeps the shown survivor with every copy's sites and adds nothing to its history", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    const a = await addLogin(t, v, "Shop", "pw-sh1", ["https://shop.test"]);
    const b = await addLogin(t, v, "Shop", "pw-sh1", ["https://shop.test/b"]);
    const shown = duplicateClusters(t.store.list(), () => null, await t.store.itemMarks()).find((c) => c.members.some((m) => m.itemId === a));
    const keepId = shown?.merge?.survivorId ?? "";
    const goneId = keepId === a ? b : a;
    expect(await t.store.mergeDuplicates([a, b], keepId, { union: true })).toEqual({ kind: "merged", removed: 1 });
    expect(t.store.get(goneId)).toBeUndefined();
    await openAskGrace(t.store);
    const kept = t.store.openItem(keepId)?.doc;
    expect([...(kept?.login?.uris ?? [])].sort()).toEqual(["https://shop.test", "https://shop.test/b"]);
    expect(kept?.login !== undefined && "passwordHistory" in kept.login).toBe(false);
  });

  it("refuses a keep that is not the plan's survivor, and writes nothing", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    const a = await addLogin(t, v, "Shop", "pw-sh1", ["https://shop.test"]);
    const b = await addLogin(t, v, "Shop", "pw-sh1", ["https://shop.test/b"]);
    const shown = duplicateClusters(t.store.list(), () => null, await t.store.itemMarks()).find((c) => c.members.some((m) => m.itemId === a));
    const notKept = shown?.merge?.survivorId === a ? b : a;
    expect(await t.store.mergeDuplicates([a, b], notKept, { union: true })).toEqual({ kind: "refused", refusal: null });
    expect(t.store.get(a)).toBeDefined();
    expect(t.store.get(b)).toBeDefined();
  });
});

describe("the breach check, inside the store", () => {
  it("leaves a failed range's passwords out, never scored 0, and counts every failed range, a thrown one too", async () => {
    const v = await makeVault();
    const t = await openTab(v);
    await addLogin(t, v, "Mail", "pw-ml2", ["https://mail.test"]);
    const failing = (await sha1UpperHex(ASK_CANARY.PASSWORD)).slice(0, 5);
    const mail = await sha1UpperHex("pw-ml2");
    expect(mail.slice(0, 5)).not.toBe(failing);
    const part = await t.store.checkBreaches(async (prefix) => (prefix === failing ? null : `${mail.slice(5)}:7\r\n`));
    expect(part.failedRanges).toBe(1);
    expect([...part.counts.values()]).toEqual([7]);
    const none = await t.store.checkBreaches(async () => {
      throw new Error("offline");
    });
    expect(none.failedRanges).toBe(none.ranges);
    expect(none.counts.size).toBe(0);
  });
});
