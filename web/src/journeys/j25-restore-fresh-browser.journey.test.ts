import { afterAll, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { isClosedDoc } from "../vault/itemclosed";
import { answerAskForReads } from "./askanswer.journey-kit";
import { Browser } from "./browser";
import { journeysUnavailable, TestInstance } from "./harness";
import { HOOK } from "./wait";

/**
 * Journey 25: a deleted shared vault is restored from a browser that signed in only after the deletion. On the first
 * browser the account makes a shared vault, saves two items into it, deletes it and signs out; that browser never acts
 * again. A second browser, holding nothing of the first's, signs the same account in; its first pull reads the
 * deleted vault's log from the server. The list of deleted vaults names the vault from the owner's own wrap (the
 * server keeps the wrap and the whole log until the purge), the restore is stored, and afterwards the two items are
 * read and a third is written.
 *
 * Every step runs the flow modules and the sync store over real HTTP against the real server in its test mode.
 */
const skip = journeysUnavailable();
if (skip) console.warn(skip);

const EMAIL = "dana@example.org";
const PW = "dana's own Horse 9 battery";

describe.skipIf(skip !== null)("journey 25: a deleted shared vault restored from a browser that signed in after the deletion", () => {
  let inst: TestInstance;

  beforeAll(async () => {
    await initSodium();
    inst = await TestInstance.start({ kind: "private", mode: "open" });
  }, HOOK.start);

  afterAll(async () => {
    await inst?.stop();
  }, HOOK.stop);

  beforeEach(() => inst.advance(61_000));

  it("the second browser lists the vault by name, restores it, reads both items and writes a third", async () => {
    // Browser A: sign-up, a shared vault with two items, its deletion.
    const a = new Browser(inst, "Dana's laptop");
    const signed = await a.signUp(EMAIL, PW);
    const va = await a.openVault(signed.opened, signed.wrap);
    const vault = await va.store.createSharedVault("Bob's");
    expect(va.store.ownsVault(vault)).toBe(true);
    await va.store.save(null, { type: "login", name: "first", login: { username: "dana", password: "pw-a1" } }, [], undefined, vault);
    await va.store.save(null, { type: "note", name: "second", notes: "kept" }, [], undefined, vault);
    expect(va.store.list().filter((i) => i.vaultId === vault).map((i) => i.doc.name).sort()).toEqual(["first", "second"]);
    const { purgeAt } = await va.store.deleteSharedVault(vault);
    expect(purgeAt).toBeGreaterThan(Date.now());
    const deleteId = va.shared.logs.verifiedState(vault)?.deleteId;
    expect(typeof deleteId).toBe("string");

    // A is gone: its session is ended, and nothing below touches it again.
    await a.signOut();

    // Browser B: a new browser profile, nothing of A's, the same account by password.
    inst.advance(61_000);
    const b = new Browser(inst, "Dana's desk");
    const r = await b.signIn(EMAIL, PW);
    expect(r.kind).toBe("opened");
    if (r.kind !== "opened") return;
    const { account, store, shared } = await b.openVault(r.opened, r.wrap, "password");
    await store.sync();
    // B's first pull already reads the deleted vault's log, so the forced refresh in listDeleted is not the road taken.
    expect(shared.logs.verifiedState(vault)?.deleteId).toBe(deleteId);

    // The list of deleted vaults: the name from the owner's own wrap, and A's deletion.
    const listed = (await store.listDeleted()).find((d) => d.vaultId === vault);
    expect(listed?.name).toBe("Bob's");
    expect(listed?.deleteId).toBe(deleteId);

    // The restore is stored; the verified log then holds no deletion.
    await store.restoreSharedVault(vault, deleteId!);
    expect(shared.logs.verifiedState(vault)?.deleteId).toBeNull();
    expect(store.notices()).toEqual([]);

    // After a sync the two items are read, and the vault takes a third item from this browser.
    await store.sync();
    expect(store.list().filter((i) => i.vaultId === vault).map((i) => i.doc.name).sort()).toEqual(["first", "second"]);
    expect(account.canSealUnder(vault)).toBe(true);
    await store.save(null, { type: "note", name: "third", notes: "from the desk" }, [], undefined, vault);
    await store.sync();
    expect(store.list().filter((i) => i.vaultId === vault).map((i) => i.doc.name).sort()).toEqual(["first", "second", "third"]);
    const third = store.list().find((i) => i.vaultId === vault && i.doc.name === "third");
    // The list holds the note closed; its text opens through the opening point a page uses.
    expect(isClosedDoc(third!.doc)).toBe(true);
    expect(JSON.stringify({ ...third!.doc, name: "" })).not.toContain("from the desk");
    await answerAskForReads(store, PW);
    expect(store.openItem(third!.itemId)?.doc.notes).toBe("from the desk");
  }, 400_000);
});
