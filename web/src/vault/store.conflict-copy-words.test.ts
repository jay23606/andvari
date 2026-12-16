// What a conflict copy's notice says on the web (core ConflictCopyNoticeWordsTest twin), chosen by the copy's road: a
// push answer's words only on the push road, a flagged row's only on the flagged road, and none of either for the
// held-newer road (never made by this build) or a road not known. The waiting line's closing by where the copy waits:
// the device forms with the offline copy, the tab forms in memory only. Each expected line is written out in full.
import { beforeAll, describe, expect, it } from "vitest";
import { ApiError } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { conflictCopyBody, noticeBody } from "../ui/Vault";
import type { Browser } from "./fakesyncserver.testkit";
import { BASE_DOC, LEASE, LOSING_DOC, playConflict, refFor, settle, type ConflictFamily } from "./conflictfiles.testkit";
import type { LifecycleNotice } from "./store";

beforeAll(async () => {
  await initSodium();
});

const base = { id: "n1", vaultId: "00000000-0000-4000-8000-0000000000aa", vaultName: "Family" };
const n = (x: Partial<LifecycleNotice> & { kind: LifecycleNotice["kind"] }): LifecycleNotice => ({ ...base, ...x }) as LifecycleNotice;
const said = (x: LifecycleNotice): string => {
  const { body, warn } = noticeBody(x);
  expect(warn, body).toBe(false);
  return body;
};

describe("a conflict copy's words, by road", () => {
  it("the waiting line on the push road: device forms with the offline copy, tab forms in memory only", () => {
    const w = "conflict-copy-waits" as const;
    expect(said(n({ kind: w, road: "push", parkedCount: 1, itemName: "Router" }))).toBe("“Router” in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.");
    expect(said(n({ kind: w, road: "push", parkedCount: 1 }))).toBe("An item in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.");
    expect(said(n({ kind: w, road: "push", parkedCount: 2 }))).toBe("2 items in “Family” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies. The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent.");
    expect(said(n({ kind: w, road: "push", parkedCount: 1, itemName: "Router", memoryOnly: true }))).toBe("“Router” in “Family” was also changed elsewhere. Your change is saved, and andvari is saving the other change as a copy. The server hasn't taken the copy yet: it's kept in this tab, and andvari keeps trying to send it. Keep this tab open, and keep andvari unlocked and signed in, until it's sent.");
    expect(said(n({ kind: w, road: "push", parkedCount: 3, memoryOnly: true }))).toBe("3 items in “Family” were also changed elsewhere. Your changes are saved, and andvari is saving the other changes as copies. The server hasn't taken them yet: they're kept in this tab, and andvari keeps trying to send them. Keep this tab open, and keep andvari unlocked and signed in, until they're sent.");
  });

  it("the waiting line on the flagged road", () => {
    const w = "conflict-copy-waits" as const;
    expect(said(n({ kind: w, road: "flagged", parkedCount: 1, itemName: "Router" }))).toBe("“Router” in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.");
    expect(said(n({ kind: w, road: "flagged", parkedCount: 1 }))).toBe("An item in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: it's kept on this device, and andvari keeps trying to send it. Stay signed in on this device until it's sent.");
    expect(said(n({ kind: w, road: "flagged", parkedCount: 2 }))).toBe("2 items in “Family” were changed in two places, so andvari is saving copies of them. The server hasn't taken them yet: they're kept on this device, and andvari keeps trying to send them. Stay signed in on this device until they're sent.");
    expect(said(n({ kind: w, road: "flagged", parkedCount: 1, memoryOnly: true }))).toBe("An item in “Family” was changed in two places, so andvari is saving a copy of it. The server hasn't taken the copy yet: it's kept in this tab, and andvari keeps trying to send it. Keep this tab open, and keep andvari unlocked and signed in, until it's sent.");
  });

  it("the left-out line by reason, count and names, on each road", () => {
    const k = "conflict-copy-files-left-out" as const;
    expect(said(n({ kind: k, road: "push", fileNames: ["lease.pdf"], sourceName: "Router" }))).toBe("The copy of the change made elsewhere to “Router” is saved, but its attached file “lease.pdf” was left out: the server no longer holds it for you.");
    expect(said(n({ kind: k, road: "push", fileNames: ["a", "b", "c"], sourceName: "Router" }))).toBe("The copy of the change made elsewhere to “Router” is saved, but 3 attached files were left out because the server no longer holds them for you: “a”, “b” and “c”.");
    expect(said(n({ kind: k, road: "push", fileNames: [], unopenableNames: [""], sourceName: "Router" }))).toBe("The copy of the change made elsewhere to “Router” is saved, but 1 attached file was left out: andvari couldn't open it.");
    expect(said(n({ kind: k, road: "push", fileNames: ["a"], unopenableNames: ["b", "c"], sourceName: "Router" }))).toBe("The copy of the change made elsewhere to “Router” is saved, but 3 attached files were left out. The server no longer holds “a” for you, and andvari couldn't open “b” and “c”.");
    expect(said(n({ kind: k, road: "push", fileNames: ["a", ""], unopenableNames: ["b"] }))).toBe("A copy of a change made elsewhere is saved, but 3 attached files were left out: the server no longer holds some for you, and andvari couldn't open the rest.");
    expect(said(n({ kind: k, road: "flagged", fileNames: ["lease.pdf"], sourceName: "Router" }))).toBe("The copy andvari made of “Router” is saved, but its attached file “lease.pdf” was left out: the server no longer holds it for you.");
    expect(said(n({ kind: k, road: "flagged", unopenableNames: ["a", "b"] }))).toBe("A copy andvari made of an item is saved, but 2 attached files were left out because andvari couldn't open them: “a” and “b”.");
  });

  it("the given-up line on each road", () => {
    const k = "conflict-copy-given-up" as const;
    expect(said(n({ kind: k, road: "push", reason: "reader", itemName: "Router" }))).toBe("andvari couldn't save the copy of the change made elsewhere to “Router”. That change is still in the item's history in the web vault and the andvari apps.");
    expect(said(n({ kind: k, road: "push", reason: "unreadable" }))).toBe("andvari couldn't save a copy of a change made elsewhere. That change is still in its item's history in the web vault and the andvari apps.");
    expect(said(n({ kind: k, road: "push", reason: "gone", itemName: "Router" }))).toBe("andvari couldn't save the copy of the change made elsewhere to “Router”: you no longer have access to the vault it was in.");
    expect(said(n({ kind: k, road: "push", reason: "gone" }))).toBe("andvari couldn't save a copy of a change made elsewhere: you no longer have access to the vault it was in.");
    expect(said(n({ kind: k, road: "push", reason: "reader", parkedCount: 2 }))).toBe("andvari couldn't save the copies of 2 changes made elsewhere. Those changes are still in the items' history in the web vault and the andvari apps.");
    expect(said(n({ kind: k, road: "flagged", reason: "reader", itemName: "Router" }))).toBe("andvari couldn't save a copy of “Router”. Nothing is lost: the copy would only have repeated a version of “Router” you can still see in the web vault and the andvari apps.");
    expect(said(n({ kind: k, road: "flagged", reason: "unreadable" }))).toBe("andvari couldn't save a copy of an item. Nothing is lost: the copy would only have repeated a version of that item you can still see in the web vault and the andvari apps.");
    expect(said(n({ kind: k, road: "flagged", reason: "gone", itemName: "Router" }))).toBe("andvari couldn't save a copy of “Router”: you no longer have access to the vault it was in.");
    expect(said(n({ kind: k, road: "flagged", reason: "gone", parkedCount: 2 }))).toBe("andvari couldn't save copies of 2 items: you no longer have access to the vault they were in.");
    // A gone vault's copy of a flagged row whose item this browser cannot name: the gone form for an unknown item.
    expect(conflictCopyBody(n({ kind: k, road: "flagged", reason: "gone" }))).toBe("andvari couldn't save a copy of an item: you no longer have access to the vault it was in.");
  });

  it("the held-newer road and an unknown road take none of the copy's words", () => {
    for (const road of ["held-newer", undefined] as const) {
      for (const kind of ["conflict-copy-waits", "conflict-copy-files-left-out", "conflict-copy-given-up"] as const) {
        const x = n({ kind, road, parkedCount: 1, itemName: "Router", sourceName: "Router", reason: "reader", fileNames: ["a"] });
        expect(noticeBody(x).body, `${kind} on ${road}`).toBe("");
      }
    }
  });
});

const fault = (): ApiError => new ApiError(500, "internal", "internal");
const allFault = (f: ConflictFamily): void => {
  f.server.refuseDownload = () => fault();
};
const waits = (b: Browser): LifecycleNotice[] => b.store.notices().filter((x) => x.kind === "conflict-copy-waits");

describe("the store picks the road, and where the copy waits", () => {
  it("a push answer's copy with the offline copy says the push road's device line", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: allFault });
    const w = waits(p.bob);
    expect(w).toHaveLength(1);
    expect(w[0]!.memoryOnly, "kept at rest").toBeUndefined();
    const line = noticeBody(w[0]!).body;
    expect(line.startsWith(`“${BASE_DOC.name}” in “`), line).toBe(true);
    expect(line.includes("was also changed elsewhere. Your change is saved"), line).toBe(true);
    expect(line.endsWith("Stay signed in on this device until it's sent."), line).toBe(true);
  });

  it("a push answer's copy without the offline copy says the tab line", async () => {
    const p = await playConflict("winner-removed-a-file", { durable: false, beforeSave: allFault });
    const w = waits(p.bob);
    expect(w).toHaveLength(1);
    expect(w[0]!.memoryOnly, "in memory only").toBe(true);
    const line = noticeBody(w[0]!).body;
    expect(line.includes("was also changed elsewhere. Your change is saved"), line).toBe(true);
    expect(line.endsWith("Keep this tab open, and keep andvari unlocked and signed in, until it's sent."), line).toBe(true);
  });

  it("a flagged row's copy says nothing, and the push road's copy keeps its own line", async () => {
    const p = await playConflict("winner-removed-a-file", { beforeSave: allFault });
    const leaseRef = refFor(LEASE);
    await p.alice.store.save(null, { ...LOSING_DOC, name: "Flagged one", attachments: [leaseRef] }, [{ id: leaseRef.id, data: LEASE.bytes() }], undefined, p.vaultId);
    await settle(p.bob, 1);
    const flaggedId = [...p.server.items.values()].find((r) => !r.deleted && r.attachmentIds.includes(leaseRef.id))!.itemId;
    p.server.items.set(flaggedId, { ...p.server.items.get(flaggedId)!, conflict: true, rev: ++p.server.rev });
    p.server.refuseDownload = () => fault();
    await settle(p.bob, 1);
    expect(waits(p.bob).filter((x) => x.road === "flagged"), "a flagged row's copy says nothing").toEqual([]);
    const push = waits(p.bob).find((x) => x.road === "push")!;
    expect(noticeBody(push).body.includes("was also changed elsewhere."), "the push road keeps its own words").toBe(true);
  });
});
