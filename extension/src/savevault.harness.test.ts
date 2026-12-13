// node --test. Where a new login is saved, in the real worker (testing/bgharness.ts): the toolbar popup's switch, the
// options page's default, the rows both list, and the save banner that names the vault and never falls back quietly.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { adItem, fromB64, open } from "./crypto.ts";
import { originKeyFor } from "./serverurl.ts";
import { frameHash } from "./statement.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";
import * as T from "./copy.ts";
import * as Offer from "./saveoffer.ts";
import { saveOfferCopy } from "./saveoffer.ts";

const SITE = "https://shop.example";
const TAB = 4;

type Msg = { type: string; [k: string]: unknown };
type W = { popup(m: Msg): Promise<any>; page(m: Msg, tab: number, origin: string): Promise<any> };
type Mutation = { mutationId: string; itemId: string; vaultId: string; item: { formatVersion: number; blob: string } };
type Acct = {
  email: string;
  password: string;
  userId: string;
  personalVaultId: string;
  vaultKeys: Map<string, Uint8Array>;
  vaultNames?: Map<string, string>;
  logs: Map<string, Uint8Array[]>;
  addSharedVault(o?: object): string;
  addItem(v: string, d: unknown, fv?: number): string;
};
type Srv = { origin: string; pushes: { mutations: Mutation[] }[] };
type World = { session: Map<string, unknown>; tabMessages: { tabId: number; msg: any }[]; trusted(): Map<string, unknown>; start(): Promise<W> };

const login = (name: string, extra: object = {}) => ({ type: "login", name, login: { username: name, password: `${name}-pw`, uris: [SITE] }, ...extra });

async function choiceWorld(opts: { decoy?: boolean } = {}) {
  const v: Record<string, string> = {};
  const ids: Record<string, string> = {};
  const made = await signedInWorld({
    setup: ({ acct }: { acct: Acct }) => {
      v.team = acct.addSharedVault({ role: "writer" });
      v.ops = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[v.team, "Team"], [v.ops, "Ops"]]);
      if (opts.decoy === true) {
        v.decoy = acct.addSharedVault({ role: "writer" });
        acct.vaultNames.set(v.decoy, "Personal");
      }
      ids.own = acct.addItem(acct.personalVaultId, login("own", { logHead: { seq: 1, hash: "cd".repeat(32) } }));
      ids.team = acct.addItem(v.team, login("team"));
    },
  });
  await settle(80);
  const acct = made.acct as unknown as Acct;
  const server = made.server as unknown as Srv;
  const world = made.world as unknown as World;
  const sentFrom = (n: number): Mutation[] => server.pushes.slice(n).flatMap((p) => p.mutations);
  const opened = (m: Mutation): any => JSON.parse(new TextDecoder().decode(open(acct.vaultKeys.get(m.vaultId)!, fromB64(m.item.blob), adItem(m.vaultId, m.itemId, m.item.formatVersion))));
  const head = (id: string) => {
    const frames = acct.logs.get(id)!;
    return { seq: frames.length - 1, hash: frameHash(frames[frames.length - 1]!) };
  };
  /** The held log of [id] marked [flag], as a later read would leave it. */
  const standAs = (id: string, flag: string) => {
    const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, id);
    const rec = world.trusted().get(name) as Record<string, unknown>;
    assert.ok(rec !== undefined, "the vault's log is held");
    world.trusted().set(name, { ...rec, flag });
  };
  return { w: made.w as unknown as W, acct, server, world, v, ids, sentFrom, opened, head, standAs };
}

const choice = async (w: W) => await w.popup({ type: "saveVaults" });
const offersTo = (world: World, from: number) => world.tabMessages.slice(from).filter((m) => m.tabId === TAB && m.msg?.type === "offerPendingSave").map((m) => m.msg.pending);
const unlockAgain = async (w: W, acct: Acct) => {
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  await settle(80);
};

test("the switch goes back to the default at lock", async () => {
  const { w, acct, v } = await choiceWorld();
  assert.equal((await choice(w)).chosen, acct.personalVaultId, "the default starts at the personal vault");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  assert.equal((await choice(w)).chosen, v.team);
  assert.equal((await choice(w)).defaultId, acct.personalVaultId, "the switch is not the default");
  await w.popup({ type: "lock" });
  await unlockAgain(w, acct);
  assert.equal((await choice(w)).chosen, acct.personalVaultId);
});

test("the switch holds over a new worker life and goes back to the default when the browser closes", async () => {
  const { w, acct, v, world } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const w2 = await world.start();
  await settle(40);
  assert.equal((await choice(w2)).chosen, v.team, "a worker the browser restarted keeps the switch");
  world.session.clear(); // the browser closes: its session storage goes
  const w3 = await world.start();
  await unlockAgain(w3, acct);
  assert.equal((await choice(w3)).chosen, acct.personalVaultId);
});

test("setting the default sets the switch, and the default outlives a lock", async () => {
  const { w, acct, v } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.ops })).ok, true);
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team, asDefault: true })).ok, true);
  const c = await choice(w);
  assert.equal(c.defaultId, v.team);
  assert.equal(c.chosen, v.team, "the switch follows the new default");
  await w.popup({ type: "lock" });
  await unlockAgain(w, acct);
  assert.equal((await choice(w)).chosen, v.team, "the switch starts at the default");
});

test("a page cannot move the switch, and a greyed row cannot be chosen", async () => {
  const { w, acct, v, standAs } = await choiceWorld();
  assert.notEqual((await w.page({ type: "setSaveVault", vaultId: v.team }, TAB, SITE))?.ok, true);
  standAs(v.team, "frozen:2");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, false);
  assert.equal((await choice(w)).chosen, acct.personalVaultId);
});

test("the rows: the personal row first, then each shared vault with its standing", async () => {
  const { w, acct, v, standAs } = await choiceWorld();
  standAs(v.ops, "withheld:2");
  const rows = (await choice(w)).rows as { vaultId: string; personal: boolean; name: string | null; reason: string }[];
  assert.deepEqual(rows[0], { vaultId: acct.personalVaultId, personal: true, name: "Personal", reason: "owner" });
  assert.deepEqual(rows.find((r) => r.vaultId === v.team), { vaultId: v.team, personal: false, name: "Team", reason: "writer", owner: { kind: "stranger" } });
  assert.deepEqual(rows.find((r) => r.vaultId === v.ops), { vaultId: v.ops, personal: false, name: "Ops", reason: "withheld", owner: { kind: "stranger" } });
});

test("a default the gate now refuses is shown by its own name, never replaced by another", async () => {
  const { w, v, standAs } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team, asDefault: true })).ok, true);
  standAs(v.team, "frozen:2");
  const c = await choice(w);
  assert.equal(c.chosen, v.team, "the switch still names the refused vault");
  assert.equal(c.defaultId, v.team);
  assert.deepEqual(c.refused, { vaultId: v.team, name: "Team" });
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.pending?.vaultRefused, true);
  assert.equal(caught.pending?.vaultName, "Team", "the banner names the refused vault, not another");
});

test("a refused banner re-offers when the switch changes, and the save lands in the new vault", async () => {
  const { w, world, v, standAs, server, sentFrom, opened, head } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team, asDefault: true })).ok, true);
  standAs(v.team, "frozen:2");
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.pending?.vaultRefused, true);
  const before = world.tabMessages.length;
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.ops })).ok, true);
  await settle(20);
  const offered = offersTo(world, before);
  assert.equal(offered.length, 1, "the open banner is offered again");
  assert.equal(offered[0].vaultRefused, false);
  assert.equal(offered[0].vaultName, "Ops");
  const n = server.pushes.length;
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: offered[0].offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(saved.savedIn, "Ops");
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => m.vaultId), [v.ops], "saved in the vault the switch now names");
  const doc = opened(sent[0]!);
  assert.equal(doc.login.password, "neo-p1");
  assert.deepEqual(doc.logHead, head(v.ops));
});

test("a banner whose vault turns refused while open becomes the refused banner, and nothing is sent", async () => {
  const { w, acct, v, standAs, server, sentFrom } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.pending?.vaultRefused, false);
  assert.equal(caught.pending?.vaultName, "Team");
  standAs(v.team, "frozen:2");
  const n = server.pushes.length;
  const saved = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(saved.ok, false);
  assert.equal(saved.pending?.vaultRefused, true, "the banner turns into the refused one");
  assert.equal(saved.pending?.vaultName, "Team");
  assert.deepEqual(sentFrom(n), [], "nothing sent, no quiet fall-back to the personal vault");
  const personal = await w.page({ type: "resolvePendingSave", action: "savePersonal" }, TAB, SITE);
  assert.equal(personal.ok, true);
  assert.deepEqual(sentFrom(n).map((m) => m.vaultId), [acct.personalVaultId]);
});

test("Save in your personal vault instead saves that one login there, and changes neither the switch nor the default", async () => {
  const { w, acct, v, standAs, server, sentFrom } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team, asDefault: true })).ok, true);
  standAs(v.team, "frozen:2");
  await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  const n = server.pushes.length;
  const saved = await w.page({ type: "resolvePendingSave", action: "savePersonal" }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(saved.savedIn, "Personal");
  assert.deepEqual(sentFrom(n).map((m) => m.vaultId), [acct.personalVaultId]);
  const c = await choice(w);
  assert.equal(c.chosen, v.team);
  assert.equal(c.defaultId, v.team);
});

test("an update goes where the login lives, whatever the switch names", async () => {
  const { w, acct, v, ids, server, sentFrom } = await choiceWorld();
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.ops })).ok, true);
  let n = server.pushes.length;
  await w.page({ type: "capturedCredential", username: "own", password: "own-n2" }, TAB, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, TAB, SITE)).pending?.offerSeq }, TAB, SITE)).ok, true);
  assert.deepEqual(sentFrom(n).map((m) => [m.vaultId, m.itemId]), [[acct.personalVaultId, ids.own]]);
  n = server.pushes.length;
  await w.page({ type: "capturedCredential", username: "team", password: "team-n2" }, TAB, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, TAB, SITE)).pending?.offerSeq }, TAB, SITE)).ok, true);
  assert.deepEqual(sentFrom(n).map((m) => [m.vaultId, m.itemId]), [[v.team, ids.team]]);
});

test("a write to the personal vault carries no logHead, even where the item held one", async () => {
  const { w, acct, ids, server, sentFrom, opened } = await choiceWorld();
  const n = server.pushes.length;
  await w.page({ type: "capturedCredential", username: "own", password: "own-n2" }, TAB, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, TAB, SITE)).pending?.offerSeq }, TAB, SITE)).ok, true);
  const sent = sentFrom(n);
  assert.deepEqual(sent.map((m) => [m.vaultId, m.itemId]), [[acct.personalVaultId, ids.own]]);
  const doc = opened(sent[0]!);
  assert.equal(doc.login.password, "own-n2");
  assert.equal("logHead" in doc, false);
});

test("a shared vault NAMED Personal never reads as the personal one: rows, banner, toast", async () => {
  const { w, acct, v, server, sentFrom } = await choiceWorld({ decoy: true });
  const rows = (await choice(w)).rows as { vaultId: string; personal: boolean; name: string | null }[];
  assert.equal(rows[0]!.personal, true);
  assert.equal(rows[0]!.vaultId, acct.personalVaultId);
  const decoy = rows.find((r) => r.vaultId === v.decoy)!;
  assert.equal(decoy.personal, false);
  assert.equal(decoy.name, null, "its name is not shown as the personal row's");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.decoy })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.pending?.vaultName, null, "the banner does not name it Personal");
  assert.equal(caught.pending?.vaultShared, true);
  // The banner and the toast say it is a shared vault, by its kind: no name can take that away.
  assert.equal(saveOfferCopy(caught.pending).parts.map((p) => p.text).join(""), T.SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED.replace("{0}", "shop.example"));
  const n = server.pushes.length;
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending?.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(saved.savedIn ?? null, null, "the toast does not name it Personal");
  assert.equal((Offer as Record<string, any>).savedToast?.(saved), T.SAVED_IN_SHARED_UNNAMED);
  assert.deepEqual(sentFrom(n).map((m) => m.vaultId), [v.decoy]);
});
