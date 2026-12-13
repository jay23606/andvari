// node --test. The save banner and the toast after a save tell a shared vault from the personal vault by the vault's
// kind (the save's vault id against the session's personal vault id), never by its name: a shared vault whose name looks
// like the personal row's, or holds a character nobody sees, still reads "the shared vault", and the personal vault is
// always named by the name andvari writes. The real background.ts, driven through testing/bgharness.ts.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import * as T from "./copy.ts";
import * as S from "./saveoffer.ts";
import { originKeyFor } from "./serverurl.ts";
import { vaultLogRecordName } from "./vaultloghold.ts";

const SITE = "https://shop.example";
const HOST = "shop.example";
const TAB = 4;
/** A Cyrillic small a in place of the Latin one. */
const LOOKALIKE = "Person" + String.fromCharCode(0x0430) + "l";
/** A zero-width space inside. */
const HIDDEN_MARK = "Pers" + String.fromCharCode(0x200b) + "onal";

const fill = (t: string, ...v: string[]) => String(t).replace(/\{(\d+)\}/g, (_, i: string) => v[Number(i)]!);
const banner = (p: any): string => S.saveOfferCopy(p).parts.map((x) => x.text).join("");
const toast = (r: any): unknown => (S as Record<string, any>).savedToast?.(r);
const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });

/** A shared vault named [name] the person may write in, the personal vault's own stored name [personalName]. */
async function namedWorld(name: string, personalName?: string) {
  const v: Record<string, string> = {};
  const made: any = await signedInWorld({
    setup: ({ acct }: { acct: any }) => {
      v.shared = acct.addSharedVault({ role: "writer" });
      v.team = acct.addSharedVault({ role: "writer" });
      acct.vaultNames = new Map([[v.shared, name], [v.team, "Team"]]);
      if (personalName !== undefined) acct.vaultNames.set(acct.personalVaultId, personalName);
    },
  });
  await settle(80);
  made.world.tabs.set(TAB, { id: TAB, url: `${SITE}/login`, active: true });
  return { ...made, v };
}

/** One login caught on [SITE] and saved through the banner, the switch on [vaultId]: the banner's words and the toast's. */
async function caughtAndSaved(w: any, vaultId: string) {
  assert.equal((await w.popup({ type: "setSaveVault", vaultId })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  return { offered: banner(caught.pending), said: toast(saved) };
}

for (const [label, name] of [
  ["a Cyrillic letter", LOOKALIKE],
] as const) {
  test(`a shared vault named Personal with ${label} is named as the shared vault it is, in the banner and the toast`, async () => {
    const { w, v } = await namedWorld(name);
    const { offered, said } = await caughtAndSaved(w, v.shared);
    assert.equal(offered, fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, name));
    assert.equal(said, fill(T.SAVED_IN_SHARED, name));
  });
}

for (const [label, name] of [
  ["exactly Personal", T.VAULT_ROW_PERSONAL],
  ["only spaces", "   "],
  // Drawn without its unseen characters, this name reads as the personal row's.
  ["Personal with a zero-width space", HIDDEN_MARK],
  // A combining grapheme joiner draws as nothing, so this name reads as the personal row's too.
  ["a combining grapheme joiner", T.VAULT_ROW_PERSONAL + String.fromCharCode(0x034f)],
] as const) {
  test(`a shared vault whose name is ${label} is the shared vault you chose, in the banner and the toast`, async () => {
    const { w, v } = await namedWorld(name);
    const { offered, said } = await caughtAndSaved(w, v.shared);
    assert.equal(offered, fill(T.SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED, HOST));
    assert.equal(said, T.SAVED_IN_SHARED_UNNAMED);
  });
}

test("the personal vault is named by andvari's own row name in the banner and the toast, whatever its stored name", async () => {
  const { w, acct } = await namedWorld("Ops", "Mine");
  const { offered, said } = await caughtAndSaved(w, acct.personalVaultId);
  assert.equal(offered, fill(T.SAVE_LOGIN_OFFER_IN, HOST, T.VAULT_ROW_PERSONAL));
  assert.equal(said, fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  // The words follow the kind, never a name the banner was handed.
  const NEW = { host: HOST, username: "a", updatesItemId: null, updatesItemName: null, updatesItemUsername: null };
  assert.equal(banner({ ...NEW, vaultName: "Mine", vaultShared: false }), fill(T.SAVE_LOGIN_OFFER_IN, HOST, T.VAULT_ROW_PERSONAL));
  assert.equal(banner({ ...NEW, vaultName: T.VAULT_ROW_PERSONAL, vaultShared: true }), fill(T.SAVE_LOGIN_OFFER_IN_SHARED_UNNAMED, HOST));
  assert.equal(toast({ ok: true, savedIn: "Mine", savedShared: false }), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  assert.equal(toast({ ok: true, savedIn: T.VAULT_ROW_PERSONAL, savedShared: true }), T.SAVED_IN_SHARED_UNNAMED);
});

test("a save approved while locked lands in the personal default, and its toast names the personal vault", async () => {
  const { w, acct, world } = await namedWorld("Ops", "Mine");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: acct.personalVaultId, asDefault: true })).ok, true);
  await w.popup({ type: "lock" });
  assert.equal((await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE)).ok, true);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE)).code, "locked");
  const from = world.tabMessages.length;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  await settle(120);
  const done = world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && m.msg?.type === "pendingSaveCommitted");
  assert.equal(done.length, 1, "the approved save landed");
  assert.equal(toast(done[0].msg), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
});

/** A save caught and approved while locked, the default on [vaultId]; [between] runs before the unlock. With [slowRead],
 *  the worker starts a new life before the unlock and its first read of the stored default is slow, so the shared
 *  vaults' keys are settled by the time the approved save asks where it goes. */
async function approvedWhileLocked(made: any, vaultId: string, opts: { between?: () => void; slowRead?: boolean } = {}) {
  const { acct, world, server } = made;
  let w = made.w;
  assert.equal((await w.popup({ type: "setSaveVault", vaultId, asDefault: true })).ok, true);
  await w.popup({ type: "lock" });
  assert.equal((await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE)).ok, true);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE)).code, "locked");
  opts.between?.();
  if (opts.slowRead === true) {
    w = await world.start();
    await settle(40);
    world.idbHold = (_db: string, op: string, key: unknown) => (op === "get" && String(key).endsWith("saveVaultDefault") ? settle(80) : null);
  }
  const from = world.tabMessages.length;
  const pushed = server.pushes.length;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  await settle(200);
  world.idbHold = null;
  const said = world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB);
  const sent = () => server.pushes.slice(pushed).flatMap((p: any) => p.mutations.map((m: any) => m.vaultId));
  return {
    w,
    committed: said.filter((m: any) => m.msg?.type === "pendingSaveCommitted"),
    offers: said.filter((m: any) => m.msg?.type === "offerPendingSave").map((m: any) => m.msg.pending),
    sent,
  };
}

test("a save approved while locked into a shared default the person may write in is offered again, and sent only on its own press", async () => {
  const made = await namedWorld("Ops");
  const { v } = made;
  const { w, committed, offers, sent } = await approvedWhileLocked(made, v.team, { slowRead: true });
  assert.deepEqual(committed, [], "nothing landed at the unlock");
  assert.deepEqual(sent(), [], "nothing was sent at the unlock");
  const last = offers.at(-1);
  assert.ok(last !== undefined, "the banner is shown again");
  assert.equal(last.vaultRefused, false);
  assert.equal(banner(last), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: last.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN_SHARED, "Team"));
  assert.deepEqual(sent(), [v.team], "the press sends it into that vault");
});

test("a save approved while locked into the personal default is sent at the unlock, with no second banner", async () => {
  const made = await namedWorld("Ops");
  const { committed, offers, sent } = await approvedWhileLocked(made, made.acct.personalVaultId);
  assert.equal(committed.length, 1);
  assert.equal(toast(committed[0].msg), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  assert.deepEqual(sent(), [made.acct.personalVaultId]);
  assert.deepEqual(offers, [], "no banner asks again");
});

test("a save approved while locked into a shared default that turned unwritable meanwhile sends nothing and shows the refused banner", async () => {
  const made = await namedWorld("Ops");
  const { v, acct, server, world } = made;
  const frozen = () => {
    const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, v.team);
    const rec = world.trusted().get(name);
    assert.ok(rec !== undefined, "the vault's log is held");
    world.trusted().set(name, { ...rec, flag: "frozen:2" });
  };
  const { committed, offers, sent } = await approvedWhileLocked(made, v.team, { between: frozen, slowRead: true });
  assert.deepEqual(committed, []);
  assert.deepEqual(sent(), []);
  const last = offers.at(-1);
  assert.ok(last !== undefined, "the banner is shown again");
  assert.equal(last.vaultRefused, true);
  // A vault the gate refuses may not be named yet; either way it is the refused banner.
  assert.ok([fill(T.SAVE_LOGIN_VAULT_NOT_WRITABLE, HOST, "Team"), fill(T.SAVE_LOGIN_VAULT_NOT_WRITABLE_UNNAMED, HOST)].includes(banner(last)), banner(last));
});

/** A login caught while locked, the default on [vaultId], and Save pressed on its banner right after the unlock, while
 *  the unlock's offer has not yet named a vault (the worker's first read of the stored default is slow). */
async function pressedBeforeAim(made: any, vaultId: string) {
  const { acct, world, server } = made;
  assert.equal((await made.w.popup({ type: "setSaveVault", vaultId, asDefault: true })).ok, true);
  await made.w.popup({ type: "lock" });
  assert.equal((await made.w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE)).ok, true);
  const w = await world.start();
  await settle(40);
  // After the slow read of the default, the unlock's offer is the first to read the vaults' standing, and that read is
  // slow too, so the press is handled before the offer named a vault.
  let armed = false;
  let held = false;
  world.idbHold = (_db: string, op: string, key: unknown) => {
    if (op !== "get") return null;
    if (String(key).endsWith("saveVaultDefault")) return settle(80).then(() => void (armed = true));
    if (!armed || held || !String(key).includes("accountStateMemory")) return null;
    held = true;
    return settle(80);
  };
  const pushed = server.pushes.length;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  const from = world.tabMessages.length;
  const first = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  const offeredFirst = world.tabMessages.slice(from).some((m: any) => m.tabId === TAB && m.msg?.type === "offerPendingSave");
  await settle(300);
  world.idbHold = null;
  const sent = () => server.pushes.slice(pushed).flatMap((p: any) => p.mutations.map((m: any) => m.vaultId));
  // The banner the page shows now: the unlock's offer, which came after the answer, is drawn over the answer's.
  const offers = world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && m.msg?.type === "offerPendingSave").map((m: any) => m.msg.pending);
  return { w, first, sent, shown: offers.at(-1) ?? first.pending, beforeAim: held && !offeredFirst };
}

test("a press on a banner that named no vault sends nothing into a shared default, and the answer names that vault", async () => {
  const made = await namedWorld("Ops");
  const { v } = made;
  const { w, first, sent, shown, beforeAim } = await pressedBeforeAim(made, v.team);
  assert.ok(beforeAim, "the press was handled before the offer named a vault");
  assert.equal(first.ok, false);
  assert.equal(first.code, "shared_vault");
  assert.deepEqual(sent(), [], "nothing was sent on that press");
  assert.ok(first.pending !== undefined, "the answer carries the offer again");
  assert.equal(first.pending.vaultShared, true);
  assert.equal(first.pending.vaultRefused, false);
  assert.equal(banner(first.pending), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
  assert.equal(banner(shown), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: shown.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN_SHARED, "Team"));
  assert.deepEqual(sent(), [v.team], "the press on the banner that named it sends it there");
});

test("a press on a banner that named no vault saves into the personal default at once", async () => {
  const made = await namedWorld("Ops");
  const { first, sent } = await pressedBeforeAim(made, made.acct.personalVaultId);
  assert.equal(first.ok, true);
  assert.equal(toast(first), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  assert.deepEqual(sent(), [made.acct.personalVaultId]);
});

test("the toast after a save approved while locked takes the same words by kind as the banner's toast", () => {
  // A save approved while locked lands at the unlock only in the personal vault (a shared one is offered again); the
  // message's words still follow the kind and the name as the banner's answer does.
  assert.equal(toast({ type: "pendingSaveCommitted", savedIn: "Team", savedShared: true }), fill(T.SAVED_IN_SHARED, "Team"));
  assert.equal(toast({ type: "pendingSaveCommitted", savedShared: true }), T.SAVED_IN_SHARED_UNNAMED);
  assert.equal(toast({ type: "pendingSaveCommitted", savedIn: T.VAULT_ROW_PERSONAL, savedShared: true }), T.SAVED_IN_SHARED_UNNAMED);
  assert.equal(toast({ type: "pendingSaveCommitted", savedIn: "Mine", savedShared: false }), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  assert.equal(toast({ type: "pendingSaveCommitted" }), T.SAVED_TO_HOARD, "an update or a card says what it always said");
});

/** A push route that stores each new mutation once, answers a replayed id from its journal, and loses the first answer. */
function losesFirst(server: { override: unknown }) {
  let n = 0;
  const journal = new Map<string, unknown>();
  server.override = (method: string, path: string, body: unknown) => {
    if (method !== "POST" || path !== "/api/v1/sync/push") return null;
    const m = (body as { mutations: { mutationId: string }[] }).mutations[0]!;
    n++;
    const done = journal.get(m.mutationId);
    if (done !== undefined) return Promise.resolve(json(200, { rev: 9, results: [done] }));
    const r = { mutationId: m.mutationId, status: "applied", newItemRev: 1 };
    journal.set(m.mutationId, r);
    if (n === 1) return Promise.reject(new TypeError("Failed to fetch"));
    return Promise.resolve(json(200, { rev: 9, results: [r] }));
  };
}

test("a lost try to a shared vault, then saved in the personal vault instead: the toast adds that the shared vault may hold it too", async () => {
  const { w, acct, server, world, v } = await namedWorld("Ops");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  losesFirst(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE)).code, "cannot_tell");
  const name = vaultLogRecordName(originKeyFor(server.origin), acct.userId, v.team);
  world.trusted().set(name, { ...(world.trusted().get(name) as object), flag: "frozen:2" });
  const saved = await w.page({ type: "resolvePendingSave", action: "savePersonal" }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), `${fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL)} ${fill(T.SAVED_ALSO_MAYBE_IN_SHARED, "Team")}`);
});

test("a lost try to a shared vault whose name reads as Personal, then saved in the personal vault: the added line names no vault", async () => {
  const { w, acct, server, v } = await namedWorld(T.VAULT_ROW_PERSONAL);
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.shared })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  losesFirst(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE)).code, "cannot_tell");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: acct.personalVaultId })).ok, true);
  await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  const saved = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), `${fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL)} ${T.SAVED_ALSO_MAYBE_IN_SHARED_UNNAMED}`);
});

test("a lost try to the personal vault, then saved in a shared vault: the toast adds that the personal vault may hold it too", async () => {
  const { w, acct, server, v } = await namedWorld("Ops");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: acct.personalVaultId })).ok, true);
  await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  losesFirst(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE)).code, "cannot_tell");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const again = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: again.pending.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), `${fill(T.SAVED_IN_SHARED, "Team")} ${T.SAVED_ALSO_MAYBE_IN_PERSONAL}`);
});

test("a retry into the same vault adds no line to the toast", async () => {
  const { w, server, v } = await namedWorld("Ops");
  assert.equal((await w.popup({ type: "setSaveVault", vaultId: v.team })).ok, true);
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  losesFirst(server);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE)).code, "cannot_tell");
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: caught.pending.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN_SHARED, "Team"));
});

/** A login caught while locked (its banner names no vault), the default on [vaultId], then the unlock and its offer: the
 *  banner drawn at the capture, the offer the unlock sent, and what was sent from here on. */
async function caughtLockedThenOffered(made: any, vaultId: string) {
  const { acct, world, server, w } = made;
  assert.equal((await w.popup({ type: "setSaveVault", vaultId, asDefault: true })).ok, true);
  await w.popup({ type: "lock" });
  const caught = await w.page({ type: "capturedCredential", username: "neo", password: "neo-p1" }, TAB, SITE);
  assert.equal(caught.ok, true);
  const from = world.tabMessages.length;
  const pushed = server.pushes.length;
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password }))?.ok, true);
  await settle(200);
  const offers = world.tabMessages.slice(from).filter((m: any) => m.tabId === TAB && m.msg?.type === "offerPendingSave").map((m: any) => m.msg.pending);
  const sent = () => server.pushes.slice(pushed).flatMap((p: any) => p.mutations.map((m: any) => m.vaultId));
  return { old: caught.pending, offered: offers.at(-1), sent };
}

test("a press on the old banner that arrives after the unlock's offer named a shared vault sends nothing, and that vault's banner is offered", async () => {
  const made = await namedWorld("Ops");
  const { v, w } = made;
  const { old, offered, sent } = await caughtLockedThenOffered(made, v.team);
  assert.ok(old !== undefined, "the capture drew a banner");
  assert.ok(offered !== undefined, "the unlock offered the banner again");
  assert.equal(banner(offered), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
  const first = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: old.offerSeq }, TAB, SITE);
  assert.deepEqual(sent(), [], "nothing was sent on the old banner's press");
  assert.equal(first.ok, false);
  assert.equal(first.code, "shared_vault");
  assert.equal(typeof old.offerSeq, "number", "the capture's banner carries its number");
  assert.notEqual(old.offerSeq, offered.offerSeq, "the offer that names the vault carries another number");
  assert.ok(first.pending !== undefined, "the answer carries the offer again");
  assert.equal(first.pending.vaultRefused, false);
  assert.equal(banner(first.pending), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: first.pending.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN_SHARED, "Team"));
  assert.deepEqual(sent(), [v.team], "the press on the banner that named it sends it there");
});

test("a press on the banner the unlock offered, naming the shared vault, sends it there", async () => {
  const made = await namedWorld("Ops");
  const { v, w } = made;
  const { offered, sent } = await caughtLockedThenOffered(made, v.team);
  assert.ok(offered !== undefined);
  const saved = await w.page({ type: "resolvePendingSave", action: "save", offerSeq: offered.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN_SHARED, "Team"));
  assert.deepEqual(sent(), [v.team]);
});

test("a press that carries no banner number sends nothing into a shared vault, and that vault's banner is offered", async () => {
  const made = await namedWorld("Ops");
  const { v, w } = made;
  const { sent } = await caughtLockedThenOffered(made, v.team);
  const first = await w.page({ type: "resolvePendingSave", action: "save" }, TAB, SITE);
  assert.equal(first.ok, false);
  assert.equal(first.code, "shared_vault");
  assert.deepEqual(sent(), []);
  assert.ok(first.pending !== undefined);
  assert.equal(banner(first.pending), fill(T.SAVE_LOGIN_OFFER_IN_SHARED, HOST, "Team"));
});

test("a press on the old banner saves into the personal default as before", async () => {
  const made = await namedWorld("Ops");
  const { old, sent } = await caughtLockedThenOffered(made, made.acct.personalVaultId);
  const saved = await made.w.page({ type: "resolvePendingSave", action: "save", offerSeq: old?.offerSeq }, TAB, SITE);
  assert.equal(saved.ok, true);
  assert.equal(toast(saved), fill(T.SAVED_IN, T.VAULT_ROW_PERSONAL));
  assert.deepEqual(sent(), [made.acct.personalVaultId]);
});
