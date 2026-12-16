// node --test. Three roads of the unlocked extension, through the real background.ts (testing/bgharness.ts) and, for
// the copy press, the drawn popup (testing/popupkit.ts) answered by that worker:
// - a login's one-time code shown and copied, and a code added to a login that has none;
// - logins listed and filled while the server cannot be reached, and a save that clashes with a change made elsewhere
//   keeping both versions;
// - a shared vault deleted and put back under the same id opening to read and fill at the next unlock, and no write of
//   any kind reaching a shared vault the account can only read.
// These state what the extension does today; they change nothing.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { askOff, settle, signedInWorld, utf8 } from "./testing/bgharness.ts";
import { drawPopup } from "./testing/popupkit.ts";
import { adItem, fromB64, open, seal, toB64 } from "./crypto.ts";
import { currentCode } from "./totp.ts";
import { conflictCopyId } from "./conflictcopy.ts";
import { COPIED_FLASH } from "./copy.ts";

const SITE = "https://shop.example";
const HOST = "shop.example";
const KEY_ONE = "JBSWY3DPEHPK3PXP";
const CODE_URI = `otpauth://totp/andvari?secret=${KEY_ONE}`;

type Msg = { type: string; [k: string]: unknown };
type W = {
  popup: (m: Msg) => Promise<any>;
  page: (m: Msg, tab: number, origin: string, frameId?: number) => Promise<any>;
  alarm: (name: string) => Promise<void>;
};
type Mutation = { mutationId: string; op: string; itemId: string; vaultId: string; item: { formatVersion: number; blob: string } };
type Listed = { itemId: string; name: string; hasTotp: boolean; readOnly: boolean };
type El = Record<string, unknown>;

const json = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const login = (name: string, extra: Record<string, unknown> = {}) => ({ type: "login", name, login: { username: name, password: `${name}-pw`, uris: [SITE], ...extra } });
const listed = async (w: W): Promise<Listed[]> => (await w.popup({ type: "allItems" })).items as Listed[];
const names = (items: Listed[]) => items.map((i) => i.name).sort();
/** The codes of the two moments around a call (a 30 s step may fall between them). */
const codesAt = (a: number, b: number) => new Set([currentCode(CODE_URI, a).code, currentCode(CODE_URI, b).code]);
/** The password a page on SITE gets for the login named [name], as a fill takes it. */
async function filled(w: W, name: string): Promise<string | undefined> {
  const m = ((await w.page({ type: "matches", host: HOST }, 3, SITE)).matches as Listed[]).find((x) => x.name === name);
  if (!m) return undefined;
  return (await w.page({ type: "reveal", itemId: m.itemId, host: HOST }, 3, SITE)).secret?.password;
}
/** The password the popup shows for [itemId] on an explicit reveal. */
const shownPassword = async (w: W, itemId: string) => (await w.popup({ type: "reveal", itemId, host: SITE, explicit: true, field: "password" })).secret?.password;
function find(e: El, pred: (e: El) => boolean, depth = 0): El | undefined {
  if (depth > 40 || e === null || typeof e !== "object") return undefined;
  if (pred(e)) return e;
  for (const k of (e.children as El[] | undefined) ?? []) {
    const f = find(k, pred, depth + 1);
    if (f) return f;
  }
  return undefined;
}

// ---- the one-time code ----

test("a login's current one-time code is shown to the popup only, and the popup's copy press copies that code", async () => {
  const { w, acct } = (await signedInWorld({ setup: ({ acct }: any) => void acct.addItem(acct.personalVaultId, login("own", { totp: CODE_URI })) })) as { w: W; acct: any };
  await askOff(w, acct.password); // the rig: this test is not about the ask before a show or copy
  const [own] = await listed(w);
  assert.equal(own!.hasTotp, true, "the login is listed with a code");
  const t0 = Date.now();
  const shown = await w.popup({ type: "totp", itemId: own!.itemId });
  const t1 = Date.now();
  assert.equal(shown.ok, true);
  assert.ok(codesAt(t0, t1).has(shown.code), `the code of this moment, computed from the stored key (got ${shown.code})`);
  assert.ok(shown.secondsLeft >= 1 && shown.secondsLeft <= 30, "with the seconds it has left");
  assert.deepEqual(await w.page({ type: "totp", itemId: own!.itemId }, 3, SITE), { ok: false }, "a page frame never gets it");

  const answers: { msg: Msg; r: any }[] = [];
  const p = await drawPopup(async (msg) => {
    const r = await w.popup(msg as Msg);
    answers.push({ msg: msg as Msg, r });
    return r;
  });
  try {
    await p.settle(150);
    // The popup draws its list only after the worker has answered, which can take longer than that on a busy machine:
    // look again until the row is drawn, for at most 10 s.
    let chip = find(p.byId("all-list"), (e) => e.className === "totp-chip");
    for (const end = Date.now() + 10_000; !chip && Date.now() < end; chip = find(p.byId("all-list"), (e) => e.className === "totp-chip")) await p.settle(10);
    assert.ok(chip, "the login's row carries the code's button");
    const codeEl = find(chip, (e) => e.className === "code");
    assert.ok(codeEl);
    const c0 = Date.now();
    await (chip.fire as (t: string) => Promise<unknown>)("click");
    await p.settle(40);
    const c1 = Date.now();
    const at = answers.findIndex((a) => a.msg.type === "totp" && a.msg.forCopy === true && a.msg.itemId === own!.itemId);
    assert.ok(at >= 0, "the press asked the worker for the code to copy");
    assert.equal(answers[at]!.r.ok, true);
    assert.ok(codesAt(c0, c1).has(answers[at]!.r.code), "and got the code of that moment");
    assert.ok(answers.slice(at).some((a) => a.msg.type === "scheduleClipboardClear"), "the code was written to the clipboard, whose clearing is then set");
    assert.equal(codeEl.textContent, COPIED_FLASH, "the button says the code was copied");
    assert.deepEqual(p.errors, []);
  } finally {
    p.dispose();
  }
});

test("a one-time code added to a login that has none is sealed into that login with nothing else changed, and its code is then shown", async () => {
  let ownId = "";
  const made = await signedInWorld({ setup: ({ acct }: any) => void (ownId = acct.addItem(acct.personalVaultId, login("own"))) });
  const w = made.w as W;
  await askOff(w, (made as any).acct.password); // the rig: this test is not about the ask before a show or copy
  const acct = made.acct as any;
  const server = made.server as unknown as { pushes: { mutations: Mutation[] }[] };
  const [own] = await listed(w);
  assert.equal(own!.hasTotp, false);
  assert.equal(own!.readOnly, false, "the login is one the popup offers the add for");
  const before = server.pushes.length;
  // The key as an enrolment page shows it for typing, with spaces.
  assert.deepEqual(await w.popup({ type: "setTotp", itemId: ownId, totp: ` ${KEY_ONE.slice(0, 8)} ${KEY_ONE.slice(8)} ` }), { ok: true });
  const sent = server.pushes.slice(before).flatMap((b) => b.mutations);
  assert.equal(sent.length, 1, "one write");
  const put = sent[0]!;
  assert.equal(put.op, "put");
  assert.equal(put.itemId, ownId);
  assert.equal(put.vaultId, acct.personalVaultId);
  const vk = acct.vaultKeys.get(acct.personalVaultId) as Uint8Array;
  const doc = JSON.parse(new TextDecoder().decode(open(vk, fromB64(put.item.blob), adItem(acct.personalVaultId, ownId, put.item.formatVersion))));
  assert.equal(doc.login.totp, CODE_URI, "the key is stored as an otpauth address");
  assert.deepEqual({ name: doc.name, username: doc.login.username, password: doc.login.password, uris: doc.login.uris }, { name: "own", username: "own", password: "own-pw", uris: [SITE] }, "the rest of the login as it was");
  assert.equal((await listed(w))[0]!.hasTotp, true, "the login is now listed with a code");
  const t0 = Date.now();
  const shown = await w.popup({ type: "totp", itemId: ownId });
  const t1 = Date.now();
  assert.equal(shown.ok, true);
  assert.ok(codesAt(t0, t1).has(shown.code), "the code of the added key");
});

// ---- the server out of reach, and a clashing save ----

test("with the server out of reach, a worker started again while unlocked still lists the logins and fills one", async () => {
  const made = await signedInWorld({
    setup: ({ acct }: any) => {
      acct.addItem(acct.personalVaultId, login("own"));
      acct.addItem(acct.personalVaultId, login("other"));
    },
  });
  const { world, server } = made as any;
  assert.deepEqual(names(await listed(made.w as W)), ["other", "own"]);
  await settle(200);
  world.servers.delete(server.origin); // from here every fetch throws "fetch failed"
  const next = (await world.start()) as W; // the browser stopped the worker and started it again
  assert.equal((await next.popup({ type: "status" })).unlocked, true, "the session is restored unlocked");
  const tried = world.log.length;
  await next.alarm("resync");
  assert.ok(world.log.length > tried, "a pull was tried and failed");
  assert.equal((await next.popup({ type: "status" })).unlocked, true, "and the session stays unlocked");
  assert.deepEqual(names(await listed(next)), ["other", "own"], "the popup lists the logins");
  assert.equal(await filled(next, "own"), "own-pw", "and a page fills one");
  // The server is served again, so the worker's own retry of the failed pull ends and the run can finish.
  world.servers.set(server.origin, server);
  await next.alarm("resync");
});

test("a save that clashes with a change made elsewhere keeps both versions: the one saved here, and the other as a copy", async () => {
  let shopId = "";
  const made = await signedInWorld({
    setup: ({ acct }: any) => void (shopId = acct.addItem(acct.personalVaultId, { type: "login", name: "shop", login: { username: "alice", password: "shop-o1", uris: [SITE] } })),
  });
  const w = made.w as W;
  const acct = made.acct as any;
  await askOff(w, acct.password); // the rig: this test is not about the ask before a show or copy
  const server = made.server as unknown as { override: ((m: string, p: string, body: any) => Response | null) | null };
  const vaultId = acct.personalVaultId as string;
  // Another device changed the same login meanwhile: the server applies this save over it and hands the other version back.
  const elsewhere = { type: "login", name: "shop", login: { username: "alice", password: "shop-e2", uris: [SITE] } };
  const elsewhereAt = Date.UTC(2026, 10, 30, 12);
  const serverItem = { itemId: shopId, vaultId, rev: 6, deleted: false, formatVersion: 1, updatedAt: elsewhereAt, blob: toB64(seal(acct.vaultKeys.get(vaultId), utf8(JSON.stringify(elsewhere)), adItem(vaultId, shopId, 1))) };
  const writes: Mutation[] = [];
  let clashed = false;
  server.override = (m, p, body) => {
    if (m !== "POST" || p !== "/api/v1/sync/push") return null;
    writes.push(...body.mutations);
    if (clashed) return null;
    clashed = true;
    return json(200, { rev: 7, results: body.mutations.map((x: Mutation) => ({ mutationId: x.mutationId, status: "conflict", newItemRev: 7, serverItem })) });
  };
  await w.page({ type: "capturedCredential", username: "alice", password: "shop-n3" }, 4, SITE);
  assert.equal((await w.page({ type: "resolvePendingSave", action: "save", offerSeq: (await w.page({ type: "pendingSave" }, 4, SITE)).pending?.offerSeq }, 4, SITE)).ok, true, "the save is said as saved");
  const copyId = conflictCopyId(shopId, 7);
  assert.deepEqual(writes.map((x) => x.itemId), [shopId, copyId], "the login was written, then a copy of the other version");
  assert.ok(writes.every((x) => x.vaultId === vaultId), "both in the personal vault");
  const items = await listed(w);
  assert.deepEqual(names(items), ["shop", "shop (conflict 2026-11-30)"], "both are listed, the copy named for the day of the other version");
  assert.equal(await shownPassword(w, shopId), "shop-n3", "the login holds the password saved here");
  assert.equal(await shownPassword(w, copyId), "shop-e2", "the copy holds the other one");
});

// ---- a shared vault deleted and put back ----

/** An unlocked session with one personal login and shared vault V (a reader's grant) holding one login; V is deleted
 *  (no grant, no rows, not in the vault list), put back under the same id with its key and rows, and the person locks
 *  and unlocks. */
async function sharedPutBack() {
  let v = "";
  const made = await signedInWorld({
    setup: ({ acct }: any) => {
      v = acct.addSharedVault({ role: "reader" });
      acct.addItem(acct.personalVaultId, login("own"));
      acct.addItem(v, login("shared"));
    },
  });
  const w = made.w as W;
  const acct = made.acct as any;
  await askOff(w, acct.password); // the rig: these tests are not about the ask before a show or copy
  assert.deepEqual(names(await listed(w)), ["own", "shared"]);
  const grants = acct.grants.filter((g: { vaultId: string }) => g.vaultId === v);
  const rows = acct.items.filter((it: { vaultId: string }) => it.vaultId === v);
  const vk = acct.vaultKeys.get(v);
  acct.grants = acct.grants.filter((g: { vaultId: string }) => g.vaultId !== v);
  acct.items = acct.items.filter((it: { vaultId: string }) => it.vaultId !== v);
  acct.vaultKeys.delete(v);
  await w.alarm("resync");
  assert.deepEqual(names(await listed(w)), ["own"], "the deleted vault's login is gone");
  acct.vaultKeys.set(v, vk);
  acct.grants.push(...grants);
  acct.items.push(...rows);
  await w.alarm("resync");
  await w.popup({ type: "lock" });
  assert.equal((await w.popup({ type: "unlock", email: acct.email, password: acct.password })).ok, true);
  await settle(80); // the shared key comes after the unlock's log read
  return { ...made, w, acct, v, server: made.server as unknown as { pushes: { mutations: Mutation[] }[] } };
}

test("a shared vault deleted and put back under the same id opens at the next unlock: its login is listed read-only and fills", async () => {
  const { w } = await sharedPutBack();
  const items = await listed(w);
  assert.deepEqual(names(items), ["own", "shared"], "the vault's login is listed again");
  const shared = items.find((i) => i.name === "shared")!;
  assert.equal(shared.readOnly, true, "read-only, as a reader's shared vault's login is here");
  assert.equal(items.find((i) => i.name === "own")!.readOnly, false);
  assert.equal(await shownPassword(w, shared.itemId), "shared-pw", "the popup shows its password");
  assert.equal(await filled(w, "shared"), "shared-pw", "and a page fills it");
});

test("nothing is written to a reader's shared vault: a changed password saved for its login and a site linked to it send no write to it", async () => {
  const { w, server } = await sharedPutBack();
  const shared = (await listed(w)).find((i) => i.name === "shared")!;
  const before = server.pushes.length;
  const caught = await w.page({ type: "capturedCredential", username: "shared", password: "shr-ch4" }, 4, SITE);
  const saved = await w.page({ type: "resolvePendingSave", action: "save" }, 4, SITE);
  const linked = await w.popup({ type: "linkUri", itemId: shared.itemId, host: "other.example" });
  assert.equal(caught.ok, true);
  assert.equal(caught.pending?.updatesItemId, shared.itemId, "the change is caught for the shared login");
  assert.equal(caught.pending?.vaultShared, true, "and the offer says the login is in a shared vault");
  assert.equal(saved.ok, false);
  assert.equal(saved.code, "shared_vault", "the save is refused as a shared vault's");
  assert.deepEqual(linked, { ok: false, error: "read-only vault" }, "the link is refused as read-only");
  const sent = server.pushes.slice(before).flatMap((b) => b.mutations);
  assert.deepEqual(sent, [], "no write left the browser");
  assert.equal(await shownPassword(w, shared.itemId), "shared-pw", "the shared login's password is as it was");
});
