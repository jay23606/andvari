import { readdirSync, readFileSync, statSync } from "node:fs";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import { afterEach, beforeAll, beforeEach, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { AskClocks, type AskRigData, canariesIn, handedOutBy, makeVault, openTab, storeInternalRoads, webRoads } from "./askgate.testkit";

/**
 * THE WEB VAULT'S WRITTEN LIST of every public member of VaultStore whose declared answer can carry text, bytes or an
 * item. These entries pin required behaviour: an entry is added, moved or removed only with a written security review.
 *  - GATED: it hands out a secret's plain text, so it goes through the ask (askgate.roads.test.ts runs a probe of
 *    each; askgate.testkit.ts webRoads);
 *  - NOT_A_SECRET: what it hands out is not a stored secret's value (each says why; the closed forms are pinned below);
 *  - STORE_INTERNAL (below): work done inside the store that hands nothing out by any route, each with a probe.
 * The scan reads store.ts itself: a public member (not `private`, not `protected`) of `export class VaultStore` whose
 * declared answer names one of CARRYING, or that declares no answer at all, must be on exactly one list. A NEW road to
 * plain text fails here until it goes through the gate and is listed.
 *
 * Read at the code the tests were written against.
 */
const GATED: Record<string, string> = {
  openItem: "THE opening point: one item whole, for one use (show, copy, export, health, staleness, the card detail)",
  openItemVersion: "the history's Show and restore: an earlier version whole",
  deletedItemDoc: "the trash: a deleted item's last version whole",
  downloadAttachment: "a file of an item, opened or saved (a file is a SHOW and is asked)",
  importProjections: "the import planner's projections: every login's password, one-time code key and notes of the vault (OPEN QUESTION in the README: gate it, or plan on keyed marks)",
  oneTimeCode: "the item detail's one-time code (16 Dec, j): the CURRENT code, its seconds left and its period only, never the key; asked like a show",
};

const NOT_A_SECRET: Record<string, string> = {
  createSharedVault: "the new vault's id",
  list: "the items in their closed form (no hidden value, no length)",
  get: "one item in its closed form",
  editItem: "the editor's copy: every hidden field KEPT, holding no value",
  itemMarks: "keyed marks made under a key of this unlock (reuse, duplicates, health)",
  itemMarksMade: "as itemMarks",
  noteSearch: "the ids of the items whose notes hold the words",
  shownVaultIds: "vault ids",
  quarantinedItems: "rows as served: sealed envelopes, never opened",
  itemVersions: "the history's versions in their closed form",
  deletedItems: "the trash's rows, each document in its closed form",
  undecryptableGrantVaults: "vault ids",
  heldVaults: "vault names and counts",
  itemsSetAside: "vault names and counts",
  moveLate: "a vault id and counts",
  moveSize: "sizes",
  owedCopiesAtRemoval: "item ids and counts",
  copySourceOf: "a sealed envelope, never opened",
  setAsideRow: "a row as served: a sealed envelope, never opened",
};

/**
 * The store-internal roads (decided): work the screens did by opening items whole, moved into the store, where it
 * is done and hands nothing of an item's secrets back by any route (its answer, a callback, an event, a field left on
 * the store). Named by what each does, not by a member's name: each is reached through the seam, and probed in
 * askgate.testkit.ts storeInternalRoads.
 */
const STORE_INTERNAL: Record<string, string> = {
  restore: "the history's Restore: an earlier version becomes the live item inside the store",
  duplicateMerge: "the health screen's clean-up of duplicates: the kept item takes what the clean-up keeps, the others go",
  stalenessRecord: "the staleness screen's record of a check, written on the item with every other field kept",
  breachCheck: "the health screen's breach check (16 Dec): hashed and matched inside the store; only a 5-hex prefix leaves, to the range fetch, and only counts come back",
  trashRestore: "the trash's Restore (16 Dec): the deleted item's last version becomes a live item inside the store; only counts come back",
  csvFormulaCheck: "the CSV export's warnings (16 Dec), drawn before its ask: worked out inside the store; only names, columns and counts come back, never a cell's text",
  duplicateDismiss: "the health screen's 'not duplicates' and its undo (16 Dec): written on each member inside the store, every other field kept; only counts or a refusal come back",
  duplicateMergeUnion: "the health screen's Merge button (16 Dec): the union clean-up planned and written inside the store; only counts or a refusal come back",
  importPlan: "the import panel's plan (16 Dec): the file is compared with the vault inside the store; the plan holds the file's own rows and the report names, never a stored value",
  itemBreachCheck: "the item detail's breach check (16 Dec, j): the password hashed inside the store, only its 5-hex prefix fetched; only a count comes back",
};

/** The types whose value is, or can hold, a secret's plain text or a whole item. */
const CARRYING = /\b(ItemDoc|VaultItem|Uint8Array|ArrayBuffer|Blob|WireItem|ImportProjections|string|unknown|any)\b/;

/** One public member of VaultStore as declared: its name and the text of its declared answer ("" when none is declared). */
interface Member {
  name: string;
  answer: string;
  declared: boolean;
}

const storeSource = (): string => readFileSync(fileURLToPath(new URL("./store.ts", import.meta.url)), "utf8");

/** Every public member of `export class VaultStore`, read from its source. */
function publicMembers(src: string): Member[] {
  const start = src.indexOf("\nexport class VaultStore");
  expect(start, "store.ts declares export class VaultStore").toBeGreaterThan(0);
  const open = src.indexOf("{", start);
  const rest = src.slice(open + 1);
  const end = rest.search(/^\}/m);
  const lines = rest.slice(0, end).split("\n");
  const head = /^ {2}((?:(?:public|private|protected|static|async|readonly|override|get|set)\s+)*)([A-Za-z_$][\w$]*)\s*(<[^(]*?>)?\s*(\(|[?!]?:|=)/;
  const out: Member[] = [];
  for (let k = 0; k < lines.length; k++) {
    const m = head.exec(lines[k]!);
    if (m === null) continue;
    const mods = m[1] ?? "";
    const name = m[2]!;
    const kind = m[4]!;
    const sig = [lines[k]!];
    if (kind === "(") {
      let j = k;
      while (!/[{;]\s*$/.test(sig[sig.length - 1]!) && j + 1 < lines.length) sig.push(lines[++j]!);
      k = j;
    }
    if (/\b(private|protected)\b/.test(mods) || name === "constructor") continue;
    const text = sig.map((s) => s.trim()).join(" ");
    if (kind === "(") {
      const at = text.lastIndexOf("):");
      const answer = at < 0 ? "" : text.slice(at + 2).replace(/\{\s*$/, "").trim();
      out.push({ name, answer, declared: at >= 0 });
    } else {
      out.push({ name, answer: sig[0]!.slice(m[0].length).trim(), declared: true });
    }
  }
  return out;
}

describe("the web vault's written list of roads to plain text", () => {
  it("every public member of VaultStore whose answer can carry text, bytes or an item is on exactly one list", () => {
    const members = publicMembers(storeSource());
    expect(members.length, "the scan found the store's members").toBeGreaterThan(50);
    const listed = new Set([...Object.keys(GATED), ...Object.keys(NOT_A_SECRET)]);
    const unlisted = members.filter((m) => (!m.declared || CARRYING.test(m.answer)) && !listed.has(m.name)).map((m) => `${m.name}: ${m.answer || "(no declared answer)"}`);
    expect(unlisted, "public members that can hand out text, bytes or an item and are on no list: put them through the gate and list them").toEqual([]);
  });

  it("the lists do not overlap, and every listed member still exists (the list cannot go stale)", () => {
    const gated = Object.keys(GATED);
    expect(gated.filter((n) => n in NOT_A_SECRET)).toEqual([]);
    const names = new Set(publicMembers(storeSource()).map((m) => m.name));
    expect([...gated, ...Object.keys(NOT_A_SECRET)].filter((n) => !names.has(n)), "listed members no longer on the store: the list changes only with a written security review").toEqual([]);
  });

  it("every GATED name has a probe, and every probe is on the list", () => {
    const probed = new Set(webRoads.map((r) => r.name));
    expect(Object.keys(GATED).filter((n) => !probed.has(n)), "gated names with no probe").toEqual([]);
    expect([...probed].filter((n) => !(n in GATED)), "probes of names not on the list").toEqual([]);
  });

  it("the ask's own road is the store's gate: the store has exactly one public gate, the askGate field", () => {
    const fields = publicMembers(storeSource()).filter((m) => /\bAskGate\b/.test(m.answer)).map((m) => m.name);
    expect(fields).toEqual(["askGate"]);
  });

  it("every store-internal road has a probe, and every probe is on the list", () => {
    const probed = new Set(storeInternalRoads.map((r) => r.name));
    expect(Object.keys(STORE_INTERNAL).filter((n) => !probed.has(n)), "store-internal roads with no probe").toEqual([]);
    expect([...probed].filter((n) => !(n in STORE_INTERNAL)), "probes of roads not on the list").toEqual([]);
  });
});

describe("the store-internal roads hand nothing out by any route", () => {
  let clocks: AskClocks;
  let v: AskRigData;
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(async () => {
    clocks = new AskClocks();
    clocks.install();
    v = await makeVault();
  });
  afterEach(() => clocks.restore());

  it("each does its work (a write reaches the server; a check that only reads writes nothing), and no stored secret or hash of one leaves by its answer, a callback, an event, or what it leaves on the store or in the browser", async () => {
    for (const road of storeInternalRoads) {
      const tab = await openTab(v);
      const what = `${road.name} (${road.what})`;
      const out = await handedOutBy(road, tab, v);
      expect(out.threw, `${what}: the road failed`).toBeUndefined();
      expect(out.wrote, road.writes ? `${what}: no write reached the server: the road did not do its work` : `${what}: a write reached the server, and this road writes nothing`).toBe(road.writes);
      expect(out.answer, `${what}: its answer holds a stored secret`).toEqual([]);
      expect(out.callbacks, `${what}: a callback was handed a stored secret`).toEqual([]);
      expect(out.events, `${what}: an event carried a stored secret`).toEqual([]);
      expect(out.leftOnTheStore, `${what}: a stored secret was left in a field of the store`).toEqual([]);
      expect(out.leftInTheBrowser, `${what}: a stored secret was left in what the browser keeps`).toEqual([]);
      expect(out.hashForms, `${what}: a hash of a stored secret was handed out or left behind`).toEqual([]);
    }
  });
});

describe("the closed forms on the NOT_A_SECRET list hold no stored secret (green on today's code)", () => {
  let clocks: AskClocks;
  let v: AskRigData;
  beforeAll(async () => {
    await initSodium();
  });
  beforeEach(async () => {
    clocks = new AskClocks();
    clocks.install();
    v = await makeVault();
  });
  afterEach(() => clocks.restore());

  it("list, get, editItem, itemVersions, deletedItems, itemMarks and noteSearch hand out none of the stored values", async () => {
    const tab = await openTab(v);
    const s = tab.store;
    const seen: Record<string, unknown> = {
      list: s.list(),
      get: [s.get(v.loginId), s.get(v.cardId)],
      editItem: [s.editItem(v.loginId), s.editItem(v.cardId)],
      itemVersions: await s.itemVersions(v.loginId, v.vaultId),
      deletedItems: await s.deletedItems(),
      itemMarks: [...(await s.itemMarks()).values()],
      noteSearch: [...(await s.noteSearch("a2"))],
      heldVaults: s.heldVaults(),
      itemsSetAside: s.itemsSetAside(),
    };
    for (const [name, value] of Object.entries(seen)) expect(canariesIn(value), `${name} handed out a stored secret`).toEqual([]);
    // The edit form holds no length either: a kept field is empty, never a run of characters as long as the value.
    const form = s.editItem(v.loginId)!.doc;
    expect(form.login?.password ?? "", "the edit form's password").toBe("");
    expect(form.notes ?? "", "the edit form's notes").toBe("");
    expect(form.login?.totp ?? "", "the edit form's one-time code key").toBe("");
  });
});

describe("only the store opens an item (green on today's code)", () => {
  /** The product files allowed to call an item's decryption, each with why. A new caller fails until it is read. */
  const DECRYPT_CALLERS: Record<string, string> = {
    "vault/store.ts": "the opening point",
    "vault/account.ts": "where the decryptions are defined",
  };
  const ATTACHMENT_CALLERS: Record<string, string> = {
    "vault/store.ts": "downloadAttachment, the gated road",
    "crypto/attachments.ts": "where it is defined",
    "export/export.ts": "opening a backup FILE the person chose to restore, never a stored item",
  };

  const srcDir = fileURLToPath(new URL("..", import.meta.url));
  function productFiles(dir: string): string[] {
    const out: string[] = [];
    for (const name of readdirSync(dir)) {
      const p = join(dir, name);
      if (statSync(p).isDirectory()) out.push(...productFiles(p));
      // conflictCopyFilesSeam.ts: the seam of the conflict copies' file tests, imported only by tests (it imports a testkit).
      else if (/\.(ts|tsx)$/.test(name) && !/\.test\.tsx?$|\.testkit\.ts$|askGateSeam\.ts$|^conflictCopyFilesSeam\.ts$/.test(name) && !p.includes(`${join("src", "journeys")}`) && !p.includes(`${join("src", "e2e")}`)) out.push(p);
    }
    return out;
  }

  it("no product file outside the list calls an item's decryption or a file's", () => {
    const decrypt = /\.(decryptItem|openKeptItem|decryptItemVersion|decryptHeldItem)\(/;
    const file = /\bdecryptAttachment\(/;
    const strayDecrypt: string[] = [];
    const strayFile: string[] = [];
    for (const p of productFiles(srcDir)) {
      const rel = relative(srcDir, p).split("\\").join("/");
      const text = readFileSync(p, "utf8");
      if (decrypt.test(text) && !(rel in DECRYPT_CALLERS)) strayDecrypt.push(rel);
      if (file.test(text) && !(rel in ATTACHMENT_CALLERS)) strayFile.push(rel);
    }
    expect(strayDecrypt, "files that open an item outside the store's opening point").toEqual([]);
    expect(strayFile, "files that open an item's file outside the store's gated road").toEqual([]);
  });
});
