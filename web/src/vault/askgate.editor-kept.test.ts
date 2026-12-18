import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import { utf8 } from "../crypto/bytes";
import { initSodium } from "../crypto/sodium";
import { Account } from "./account";
import { KEPT_MARK, keptFields } from "./itemclosed";
import { AskClocks, asking, gateIsStub, makeVault, openTab, settledOf, type AskTab, yes } from "./askgate.testkit";
import type { SecretField } from "./store";

/**
 * Asking before showing or copying, the editor's KEPT form on the web vault (these cases pin required behaviour; change
 * one only with a written security review). An item edited without revealing its secrets keeps each one without ever loading it
 * into the editor: the editor's copy holds no value; a save writes the stored value back unchanged, byte for byte,
 * taken from the sealed item inside the store; the save asks nothing and opens no grace; the earlier passwords stay as
 * they were (an untouched password is not "changed"). A typed value replaces only its own field.
 */

/** Values whose bytes a careless round trip would change: two forms of e-acute, a space and a tab, a zero-width space, a key. */
const TRICKY_PASSWORD = "pw-\u00E9e\u0301 \t\u200B\u{1F511}-Rk2";
const TRICKY_NOTES = "line one\r\nline two\u2028\u00A0end ";
const TOTP_KEY = "JBSWY3DPEHPK3PXP";
const HISTORY = [{ password: "pw-earlier-Vq3", retiredAt: 1_700_000_000_000 }];

let clocks: AskClocks;

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  clocks = new AskClocks();
  clocks.install();
});
afterEach(() => {
  clocks.restore();
  vi.restoreAllMocks();
});

/** A tab whose vault also holds the tricky login, served as a row of its own (no editor and no ask made it). */
async function trickyTab(): Promise<{ tab: AskTab; loginId: string; vaultId: string }> {
  const v = await makeVault();
  const doc: ItemDoc = {
    type: "login",
    name: "Tricky",
    notes: TRICKY_NOTES,
    login: { username: "robin", password: TRICKY_PASSWORD, uris: ["https://tricky.test"], totp: TOTP_KEY, passwordHistory: HISTORY },
  };
  const id = v.account.newItemId();
  const up = v.account.encryptItem(v.vaultId, id, doc);
  v.rows.push({ itemId: id, vaultId: v.vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
  return { tab: await openTab(v), loginId: id, vaultId: v.vaultId };
}

/** The stored value of [field], read through the one road (the ask, answered), or through the opening point where no gate is wired. */
async function stored(tab: AskTab, itemId: string, field: SecretField): Promise<string | null> {
  if (gateIsStub(tab.gate)) {
    const doc = tab.store.openItem(itemId)?.doc;
    return (field === "password" ? doc?.login?.password : field === "notes" ? doc?.notes : doc?.login?.totp) ?? null;
  }
  const p = tab.gate.requestSecret(itemId, field, "show");
  if (tab.gate.ask !== null) await yes(tab.gate, clocks);
  return p;
}

/** Every document the store sealed to SEND for [itemId] while [run] ran (the local pre-edit snapshot is not one). */
async function sealedDocs(itemId: string, run: () => Promise<void>): Promise<ItemDoc[]> {
  const seen: ItemDoc[] = [];
  const keep = (id: unknown, doc: unknown) => {
    if (id === itemId) seen.push(structuredClone(doc as ItemDoc));
  };
  const a = vi.spyOn(Account.prototype, "encryptItem");
  const b = vi.spyOn(Account.prototype, "sealItem");
  await run();
  for (const call of a.mock.calls) keep(call[1], call[2]);
  for (const call of b.mock.calls) keep(call[1], call[2]);
  return seen;
}

/**
 * The time limit of a case that signs up and reads back through a yes: each runs Argon2id at the client's lowest accepted
 * cost (askgate.testkit.ts). About 5 s alone, so a whole web run on a busy machine (five times slower seen in
 * askgate.roads.test.ts) can reach the default 30 s. The limit is set well above that, and it still ends a run that hangs.
 */
const KEY_WORK_LIMIT_MS = 300_000;

describe("the editor's kept form on the web vault", () => {
  it("a title-only save of the editor's copy writes every hidden value back byte for byte, asks nothing, opens no grace, and keeps the earlier passwords", async () => {
    const { tab, loginId, vaultId } = await trickyTab();
    const form = tab.store.editItem(loginId)!.doc;
    expect(keptFields(form).sort(), "the editor's copy names the hidden fields as kept").toEqual(["notes", "password", "totp"]);
    expect(JSON.stringify(form)).not.toContain(TRICKY_PASSWORD);
    expect(JSON.stringify(form)).not.toContain("pw-earlier-Vq3");
    const opened = vi.spyOn(tab.store, "openItem");
    const asked = vi.spyOn(tab.gate, "requestSecret");
    const docs = await sealedDocs(loginId, () => tab.store.save(loginId, { ...form, name: "Tricky 2" }, [], undefined, vaultId));
    expect(opened, "the save opened the item to its caller").not.toHaveBeenCalled();
    expect(asked, "the save went through the ask").not.toHaveBeenCalled();
    expect(tab.gate.ask, "the save put an ask on show").toBeNull();
    // What was sealed: the stored values, byte for byte, the earlier passwords as they were, and no mark.
    expect(docs.length, "the store sealed the edited item").toBeGreaterThan(0);
    for (const d of docs) {
      expect(d.name).toBe("Tricky 2");
      expect(utf8(d.login?.password ?? ""), "the password's bytes").toEqual(utf8(TRICKY_PASSWORD));
      expect(utf8(d.notes ?? ""), "the notes' bytes").toEqual(utf8(TRICKY_NOTES));
      expect(d.login?.totp).toBe(TOTP_KEY);
      expect(d.login?.passwordHistory, "an untouched password went into the earlier passwords").toEqual(HISTORY);
      expect(KEPT_MARK in d).toBe(false);
    }
    // No grace was opened by the save: the next show is asked (where a gate is wired).
    if (!gateIsStub(tab.gate)) {
      const p = tab.gate.requestSecret(loginId, "password", "show");
      expect((await settledOf(p)).done, "the kept save opened a grace").toBe(false);
      asking(tab.gate);
      tab.gate.cancelAsk();
    }
    // Read back through the one road: the same bytes.
    expect(utf8((await stored(tab, loginId, "password")) ?? "")).toEqual(utf8(TRICKY_PASSWORD));
  }, KEY_WORK_LIMIT_MS);

  it("a typed password replaces only the password; the other kept fields stay as stored", async () => {
    const { tab, loginId, vaultId } = await trickyTab();
    const form = tab.store.editItem(loginId)!.doc;
    const typed = { ...form, login: { ...form.login, password: "pw-typed-Nz7" }, [KEPT_MARK]: keptFields(form).filter((f) => f !== "password") } as ItemDoc;
    const docs = await sealedDocs(loginId, () => tab.store.save(loginId, typed, [], undefined, vaultId));
    expect(docs.length).toBeGreaterThan(0);
    for (const d of docs) {
      expect(d.login?.password).toBe("pw-typed-Nz7");
      expect(utf8(d.notes ?? "")).toEqual(utf8(TRICKY_NOTES));
      expect(d.login?.totp).toBe(TOTP_KEY);
    }
  });

  it("the editor's copy holds nothing of a secret's length: a kept field is empty, whatever the stored value's length", async () => {
    const v = await makeVault();
    const lengths = [1, 8, 9, 300];
    for (const n of lengths) {
      const id = v.account.newItemId();
      const doc: ItemDoc = { type: "login", name: `L${n}`, notes: "n".repeat(n), login: { username: "u", password: "p".repeat(n), totp: TOTP_KEY } };
      const up = v.account.encryptItem(v.vaultId, id, doc);
      v.rows.push({ itemId: id, vaultId: v.vaultId, rev: 1, createdAt: 0, updatedAt: 1, deleted: false, conflict: false, formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob });
    }
    const fresh = await openTab(v);
    for (const it of fresh.store.list().filter((i) => /^L\d+$/.test(i.doc.name))) {
      const form = fresh.store.editItem(it.itemId)!.doc;
      expect([form.login?.password ?? "", form.notes ?? "", form.login?.totp ?? ""], it.doc.name).toEqual(["", "", ""]);
    }
  });

  it("revealing a kept field in the editor goes through the ask: outside the grace it is asked, inside it comes at once", async () => {
    const { tab, loginId } = await trickyTab();
    const p = tab.gate.requestSecret(loginId, "password", "show");
    expect((await settledOf(p)).done, "the editor's Show handed the value over with no ask").toBe(false);
    asking(tab.gate);
    expect(await yes(tab.gate, clocks)).toBe("ok");
    expect(await p).toBe(TRICKY_PASSWORD);
    const q = await settledOf(tab.gate.requestSecret(loginId, "notes", "show"));
    expect(q.done && q.value, "inside the grace the next Show comes at once").toBe(TRICKY_NOTES);
  });
});
