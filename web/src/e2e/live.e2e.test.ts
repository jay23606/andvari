// @ts-nocheck -- drives routes the cut-over deleted (invites, lookup, typed pins); design §15 has the tests and CI rewrite this
// file on `andvari setup --test`. Until then it is skipped (no ANDVARI_E2E) and no longer type-checked. Its sign-up and
// sign-in already go through the live flows (onboardflow startSignup / completeSignup / signIn), never the old roads.
import "fake-indexeddb/auto";
import { IDBFactory as FakeIDBFactory } from "fake-indexeddb";
import { readFileSync, writeFileSync } from "node:fs";
import { beforeAll, describe, expect, it } from "vitest";
import { ApiClient } from "../api/client";
import { DeviceIdentity, memoryStorage } from "../api/devicesecret";
import type { ItemDoc, Mutation, WireItem } from "../api/types";
import { fromB64, toB64 } from "../crypto/bytes";
import { assertServerKdfParams } from "../crypto/keys";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import { MailSink } from "../journeys/harness";
import { createWebContext, type WebContext, writeSignupRecovery } from "../ui/opensession";
import { Account, deviceName } from "../vault/account";
import { shortIdentityFingerprint } from "../crypto/fingerprint";
import { NullCache, openVaultCache, vaultDbName } from "../vault/idbcache";
import { isClosedDoc } from "../vault/itemclosed";
import { confirmKit } from "../vault/kitflow";
import { completeSignup, settlePin, signIn, startSignup } from "../vault/onboardflow";
import { runPow } from "../vault/pow";
import { VaultStore } from "../vault/store";
import { memoryClientState } from "../vault/accountstatesync";

/** A device that never confirmed a personal vault (each phase here is a fresh process) is asked once;
 *  confirm the served wrap the way the UI does (co-holders shown, then accepted). No-op on an established device. */
async function confirmPersonalOnce(store: VaultStore, account: Account): Promise<void> {
  if (account.personalStatus !== "proposed") return;
  await store.describePersonalChange();
  store.acceptPersonalChange();
}

/** A put for a NEW personal item, built in the test (the store's put builder is private). */
function newPut(account: Account, itemId: string, doc: ItemDoc): Mutation {
  const up = account.encryptItem(account.personalVaultId, itemId, doc);
  return { mutationId: crypto.randomUUID(), op: "put", itemId, vaultId: account.personalVaultId, baseItemRev: 0, item: { formatVersion: up.formatVersion, attachmentIds: [], blob: up.blob } };
}

/** One browser profile on BASE as the app builds it (ui/opensession.ts): its own device storage, transport, wire client and pins. */
function browserOn(): WebContext {
  const storage = memoryStorage();
  return createWebContext(new ApiClient(BASE!), BASE!, storage, null, new DeviceIdentity(storage));
}

/** The first screen: settle the pin; a browser with none confirms the Trust Gate for exactly the chain shown (journeys/browser.ts). */
async function settle(ctx: WebContext) {
  const s = await settlePin(ctx.pins, ctx.origin);
  if (s.kind === "pinned") return s.pin;
  if (s.first.kind !== "needs_trust_gate") throw new Error(`the pin did not settle: ${JSON.stringify(s.first)}`);
  const r = ctx.pins.confirmTrustGate(s.first.ticket);
  if (r.kind !== "pinned") throw new Error(`the Trust Gate did not pin: ${r.kind}`);
  return r.pin;
}

/**
 * Sign-up through the live flow, as the screens run it (journeys/browser.ts signUp): the emailed code read from the test
 * server's mail sink (ANDVARI_E2E_MAIL), the proof of work the policy asks for, register with the sign-in public key, the
 * recovery record, and the kit confirmed. Returns the flow's outcome and the sign-up ticket it spent.
 */
async function signUp(ctx: WebContext, email: string, password: string, displayName: string, device: string) {
  const pin = await settle(ctx);
  const policy = await ctx.wire.clientPolicy();
  const sink = new MailSink(MAIL_DIR);
  const seen = sink.count(email, "signup_code");
  const started = await startSignup({
    wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, email, ageConfirmed: true, powBits: policy.signup.powBits,
    pow: (e, bits) => runPow(e, bits, Date.now()),
  });
  if (started.kind !== "sent") throw new Error(`sign-up did not start: ${JSON.stringify(started)}`);
  const text = (await sink.awaitMail(email, "signup_code", seen)).text;
  const code = /(?<![0-9])([0-9]{6})(?![0-9])/.exec(text)?.[1];
  if (!code) throw new Error(`no code in ${text}`);
  const ticket = (await ctx.wire.signupVerify(email, code)).signupTicket;
  const done = await completeSignup({
    wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, pin, policy, email, displayName, password,
    signupTicket: ticket, ageConfirmed: true, deviceName: device, nowMs: Date.now(),
  });
  if (done.kind !== "registered") throw new Error(`registration failed: ${JSON.stringify(done)}`);
  const w = await writeSignupRecovery(ctx, done.opened, Date.now());
  if (w !== "written") throw new Error(`the recovery record was not written: ${w}`);
  const k = await confirmKit(ctx.wire, done.recoveryPieceId);
  if (k.kind !== "confirmed") throw new Error(`the kit confirmation was not recorded: ${k.kind}`);
  return { done, ticket, pin, policy };
}

/** Password sign-in from the first screen through the live flow (onboardflow signIn: the signed login, then the unlock checks). */
async function signInOn(ctx: WebContext, email: string, password: string, device: string) {
  await settle(ctx);
  const r = await signIn({ wire: ctx.wire, pins: ctx.pins, origin: ctx.origin, email, password, deviceName: device, session: null, knownIdentityPub: null });
  if (r.kind !== "opened") throw new Error(`sign-in did not open the vault: ${r.kind === "refused" ? r.error.code : r.kind}`);
  return r;
}

/**
 * Live end-to-end against a running andvari server (the real shadowJar), reusing the
 * actual web client code paths (Account crypto, VaultStore sync, ApiClient + real
 * WebSocket), in three phases across a SIGKILL of the server to prove crash-durable idempotency.
 * It was written for the earlier server, which a script started with a bootstrap token
 * (ANDVARI_BOOTSTRAP_TOKEN); the rebuilt server has none, and no script runs this file now
 * (scripts/e2e.sh runs the web journeys in web/src/journeys/).
 *
 * Skipped entirely unless ANDVARI_E2E (base URL) is set.
 */
const BASE = process.env.ANDVARI_E2E;
const PHASE = process.env.ANDVARI_E2E_PHASE ?? "a";
/**
 * Phase selection used to be an early `return` inside each test body, so
 * the two phases NOT selected were counted by vitest as passes — every phase printed "Tests 3
 * passed (3)" while it had proved exactly one thing, and any value this file did not recognise
 * (a typo, a renamed phase, a fourth phase added to the script before the test learned it)
 * made all three "pass" in about a second with the script still announcing E2E PASSED. That is
 * the collected-nothing trap scripts/verify.sh explicitly guards against ("node --test EXITS 0
 * WHEN IT COLLECTED NOTHING … assert both"), reproduced in the one suite that talks to a real
 * server. Unselected phases are now reported as SKIPPED (it.runIf below), so the runner's own
 * count is the truth, and an unknown phase is a hard failure at collection rather than a green
 * run that proved nothing.
 */
const PHASES = ["a", "b", "c"] as const;
if (!(PHASES as readonly string[]).includes(PHASE)) {
  throw new Error(
    `ANDVARI_E2E_PHASE=${JSON.stringify(PHASE)} is not one of ${PHASES.join("/")} — refusing to pass vacuously`,
  );
}
const STATE = process.env.ANDVARI_E2E_STATE ?? "/tmp/andvari-e2e-state.json";
/** The mail sink folder of the test server (`andvari setup --test`), where the sign-up codes land. */
const MAIL_DIR = process.env.ANDVARI_E2E_MAIL ?? "";

interface State {
  email: string;
  password: string;
  userId: string;
  personalVaultId: string;
  tokens: { accessToken: string; refreshToken: string };
  item1Id: string;
  item1MutationId: string;
}

// ---- PHASE C (offline durable cache) raw-IndexedDB inspection/tamper helpers ----
// The cache APIs (idbcache.ts / store.ts) are FROZEN; these read/tamper the DB out of
// band to prove at-rest ciphertext-only, the §B.4 coherence discard, etc.

const idbFactory = (): IDBFactory => (globalThis as { indexedDB?: IDBFactory }).indexedDB!;

function rawReq<T>(r: IDBRequest<T>): Promise<T> {
  return new Promise((resolve, reject) => {
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
}

/** Open an EXISTING cache DB at its current version (no schema change / upgrade). */
function rawOpenExisting(name: string): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const r = idbFactory().open(name);
    r.onsuccess = () => resolve(r.result);
    r.onerror = () => reject(r.error);
  });
}

/** True iff `sentinel` appears in `s` either RAW or after a base64url decode — ciphertext
 *  decodes to random bytes, so a cleartext leak would surface as ASCII in one of the two. */
function stringHasSentinel(s: string, sentinel: string): boolean {
  if (s.includes(sentinel)) return true;
  if (s.length < 8 || !/^[A-Za-z0-9_-]+$/.test(s)) return false;
  let bytes: Uint8Array;
  try {
    bytes = fromB64(s);
  } catch {
    return false;
  }
  let bin = "";
  for (const b of bytes) bin += String.fromCharCode(b);
  return bin.includes(sentinel);
}

/** Recursively hunt the sentinel through every value — strings (raw + base64-decoded),
 *  byte blobs, arrays, and object properties. Returns a path hint on a hit, else null. */
function deepFindSentinel(v: unknown, sentinel: string, path: string): string | null {
  if (typeof v === "string") return stringHasSentinel(v, sentinel) ? `${path} (string)` : null;
  if (v instanceof Uint8Array || v instanceof ArrayBuffer) {
    const bytes = v instanceof ArrayBuffer ? new Uint8Array(v) : v;
    let bin = "";
    for (const b of bytes) bin += String.fromCharCode(b);
    return bin.includes(sentinel) ? `${path} (bytes)` : null;
  }
  if (Array.isArray(v)) {
    for (let i = 0; i < v.length; i++) {
      const hit = deepFindSentinel(v[i], sentinel, `${path}[${i}]`);
      if (hit) return hit;
    }
    return null;
  }
  if (v && typeof v === "object") {
    for (const k of Object.keys(v)) {
      const hit = deepFindSentinel((v as Record<string, unknown>)[k], sentinel, `${path}.${k}`);
      if (hit) return hit;
    }
    return null;
  }
  return null;
}

/** Enumerate EVERY record + key of EVERY object store and scan for the sentinel (A2 tripwire). */
async function scanCacheForSentinel(dbName: string, sentinel: string): Promise<string | null> {
  const db = await rawOpenExisting(dbName);
  try {
    for (const storeName of Array.from(db.objectStoreNames)) {
      const store = db.transaction(storeName, "readonly").objectStore(storeName);
      const values = await rawReq(store.getAll());
      const keys = await rawReq(store.getAllKeys());
      const vHit = deepFindSentinel(values, sentinel, `${storeName}.value`);
      if (vHit) return vHit;
      const kHit = deepFindSentinel(keys as unknown[], sentinel, `${storeName}.key`);
      if (kHit) return kHit;
    }
    return null;
  } finally {
    db.close();
  }
}

/** Tear the cache out-of-band between sessions (the drill-3 corruption): wipe the grants
 *  store's contents (the design's example), inject a residue row that never came from the
 *  server, and tamper kv:userId so the §B.4 (i) open-time coherence check discards it whole. */
async function tearCache(dbName: string, poison: WireItem): Promise<void> {
  const db = await rawOpenExisting(dbName);
  try {
    const tx = db.transaction(["grants", "items", "kv"], "readwrite");
    tx.objectStore("grants").clear();
    tx.objectStore("items").put(poison);
    tx.objectStore("kv").put({ key: "userId", value: "MALLORY-torn-tamper" });
    await new Promise<void>((resolve, reject) => {
      tx.oncomplete = () => resolve();
      tx.onabort = () => reject(tx.error);
    });
  } finally {
    db.close();
  }
}

describe.skipIf(!BASE)("live server e2e", () => {
  beforeAll(async () => {
    await initSodium();
  });

  it.runIf(PHASE === "a")("phase A: enroll, push, second client sees it over WebSocket < 2s", async () => {
    const email = "e2e-admin@monahanhosting.com";
    const password = "correct horse battery staple e2e";
    // Sign-up through the live flow (the signed registration), on a browser profile of its own.
    const a = browserOn();
    const signedUp = await signUp(a, email, password, "E2E Admin", "e2e-client-a");
    const session = signedUp.done.session;
    const account = Account.fromOpened(signedUp.done.opened, signedUp.done.wrap);
    const clientA = a.client;
    const storeA = new VaultStore(clientA, account);
    await storeA.sync();

    // Second client (same account, fresh device) with a real WebSocket dirty-bell; signed in through the live flow.
    const b = browserOn();
    const signedB = await signInOn(b, email, password, "e2e-client-b");
    const clientB = b.client;
    const accountB = Account.fromOpened(signedB.opened, signedB.wrap);
    const storeB = new VaultStore(clientB, accountB);
    await storeB.sync();

    let bellRev = 0;
    let wsOpen = false;
    const closeWs = clientB.events((rev) => { bellRev = rev; }, () => {}, () => { wsOpen = true; });
    // The ticket mint adds a REST round-trip before the upgrade — await the actual
    // socket-open signal instead of a blind settle window. onOpen now means REGISTERED
    // (client.ts: it fires on the server's "pong" to the open-time "ping", and the echo
    // loop starts after notifier.register()), because a push that beats registration
    // rings no bell and the notifier has no replay — under load the gate lost exactly
    // that race (push 3 ms after the 101, no bell in 10 s; seen on 2026-09-13).
    const openDeadline = Date.now() + 5000;
    while (!wsOpen && Date.now() < openDeadline) await new Promise((r) => setTimeout(r, 25));
    expect(wsOpen, "client B's WebSocket opened (ticket mint + upgrade)").toBe(true);

    // A pushes an item.
    const item1Id = account.newItemId();
    const m1 = newPut(account, item1Id, { type: "login", name: "GitHub", login: { username: "jacob", password: "s3cret-e2e" } });
    await clientA.push([m1]);

    // B should get a bell, then pull + decrypt the item, within 2s.
    const deadline = Date.now() + 2000;
    while (bellRev === 0 && Date.now() < deadline) await new Promise((r) => setTimeout(r, 50));
    expect(bellRev, "client B received a WebSocket rev bell").toBeGreaterThan(0);

    await storeB.sync();
    const seen = storeB.list().find((i) => i.itemId === item1Id);
    expect(seen, "client B decrypted A's item").toBeDefined();
    // Held closed in the list; the password opens through the opening point a page uses.
    expect(isClosedDoc(seen!.doc)).toBe(true);
    expect(JSON.stringify({ ...seen!.doc, name: "" })).not.toContain("s3cret-e2e");
    expect(storeB.openItem(item1Id)?.doc.login?.password).toBe("s3cret-e2e");
    closeWs();

    // Attachment E2E (P4): A saves an item with an encrypted attachment; B syncs,
    // downloads, and decrypts it byte-for-byte.
    const attData = randomBytes(100_000); // crosses the 64 KiB chunk boundary
    const attRef = { id: crypto.randomUUID(), name: "e2e-blob.bin", size: attData.length, fileKey: toB64(randomBytes(32)) };
    await storeA.save(null, { type: "note", name: "with attachment", attachments: [attRef] }, [{ id: attRef.id, data: attData }]);
    await storeB.sync();
    const withAtt = storeB.list().find((i) => i.doc.name === "with attachment");
    expect(withAtt, "client B sees the attachment item").toBeDefined();
    expect(withAtt!.doc.attachments?.[0]?.id).toBe(attRef.id);
    const refB = withAtt!.doc.attachments![0]!;
    const roundtripped = await storeB.downloadAttachment(withAtt!, refB);
    expect(roundtripped.length, "attachment decrypts to the original size").toBe(attData.length);
    expect(Buffer.from(roundtripped).equals(Buffer.from(attData)), "attachment bytes survive the roundtrip").toBe(true);

    // Invite flow (P4): the admin generates an invite; a BRAND-NEW user registers with
    // it (needs the invite once), then that user's SECOND device only needs email+password.
    const inviteEmail = `e2e-invitee-${Date.now()}@monahanhosting.com`;
    const invite = await clientA.adminInvite(inviteEmail, false);
    expect(invite.inviteToken, "admin got a one-time invite token").toBeTruthy();
    expect(invite.email).toBe(inviteEmail);

    const inviteePw = "invitee master password e2e";
    // The invitee signs up through the live flow (the signed registration on an emailed sign-up ticket).
    const c = browserOn();
    const enrolled = await signUp(c, inviteEmail, inviteePw, "E2E Invitee", "invitee-device-1");
    const sessionC = enrolled.done.session;
    expect(sessionC.userId, "invitee enrolled a fresh account").toBeTruthy();
    expect(sessionC.role, "invitee is NOT an admin").toBe("member");

    // Reusing the same sign-up ticket must fail (one-time), through the live registration on a fresh browser.
    const dupCtx = browserOn();
    const dupPin = await settle(dupCtx);
    let inviteReused = false;
    try {
      const dup = await completeSignup({
        wire: dupCtx.wire, pins: dupCtx.pins, origin: dupCtx.origin, pin: dupPin, policy: enrolled.policy, email: inviteEmail,
        displayName: "dup", password: "dup master password e2e", signupTicket: enrolled.ticket, ageConfirmed: true,
        deviceName: "dup-device", nowMs: Date.now(),
      });
      inviteReused = dup.kind !== "registered";
    } catch { inviteReused = true; }
    expect(inviteReused, "a consumed sign-up ticket cannot be reused").toBe(true);

    // The invitee's SECOND device: email + password only, no invite. Vault syncs. Signed in through the live flow.
    const c2 = browserOn();
    const signedC2 = await signInOn(c2, inviteEmail, inviteePw, "invitee-device-2");
    const sessionC2 = signedC2.session;
    expect(sessionC2.userId, "invitee's 2nd device signs in with just email+password").toBe(sessionC.userId);
    const clientC2 = c2.client;
    const accountC2 = Account.fromOpened(signedC2.opened, signedC2.wrap);
    const storeC2 = new VaultStore(clientC2, accountC2);
    await storeC2.sync(); // proves the fresh device can pull + decrypt its own (empty) vault

    // Family sharing (P5) over the real routes + WebSocket: admin A creates a shared vault,
    // adds invitee C as writer after the out-of-band fingerprint check, C's dirty-bell fires,
    // C decrypts A's shared item; A removes C; C's next sync purges the vault.
    // Created through the store, which records this account's own evidence that it owns the vault (the
    // owner-only add below is refused on the server's role label alone).
    const share = { vaultId: await storeA.createSharedVault("Family") };
    expect(storeA.ownsVault(share.vaultId), "the creator's ownership record").toBe(true);
    await storeA.save(null, { type: "login", name: "shared-wifi", login: { username: "home", password: "sh4red" } }, [], undefined, share.vaultId);

    const lookedUp = await clientA.lookupUser(inviteEmail);
    expect(lookedUp.userId).toBe(sessionC.userId);
    // The fingerprint the owner verifies must equal what the member's own client shows.
    expect(await accountC2.identityFingerprintShort()).toBe(await shortIdentityFingerprint(fromB64(lookedUp.identityPub)));
    // Each side verifies the other ONCE (the household ceremony: typed 32-hex code from the
    // other person's screen), then the owner's store signs a v2 grant to the PINNED key and dual-sends the v1 seal.
    expect(await storeA.verifyMemberTyped(lookedUp, await accountC2.identityFingerprintShort(), inviteEmail), "owner pins the invitee").not.toBeNull();
    const ownerServed = await clientC2.userIdentity(account.userId);
    expect(await storeC2.verifyMemberTyped(ownerServed, await account.identityFingerprintShort()), "invitee pins the owner").not.toBeNull();
    await storeA.addVaultMember(share.vaultId, sessionC.userId, "writer", { typedEmail: inviteEmail }); // the pin records the typed email

    let shareBell = 0;
    let cOpen = false;
    const closeC = clientC2.events((rev) => { shareBell = rev; }, () => {}, () => { cOpen = true; });
    const openBy = Date.now() + 5000;
    while (!cOpen && Date.now() < openBy) await new Promise((r) => setTimeout(r, 25));
    // A already added C above; a fresh push rings C's bell within 2 s.
    await storeA.save(null, { type: "note", name: "shared-note" }, [], undefined, share.vaultId);
    const shareDeadline = Date.now() + 2000;
    while (shareBell === 0 && Date.now() < shareDeadline) await new Promise((r) => setTimeout(r, 50));
    expect(shareBell, "invitee got a WebSocket bell for the shared vault").toBeGreaterThan(0);
    closeC();

    await storeC2.sync();
    expect(storeC2.list().some((i) => i.doc.name === "shared-wifi"), "invitee decrypted the owner's shared item").toBe(true);
    expect(accountC2.roleFor(share.vaultId), "invitee holds the writer role").toBe("writer");
    expect(accountC2.keySource(share.vaultId), "the key came from a VERIFIED v2 grant, not the v1 seal").toBe("signed-grant");

    // The owner's store mints the spec 03 §11 removal proof; a bodyless client call here
    // would pin the proofless shape the production Sharing screen used to send.
    await storeA.removeVaultMember(share.vaultId, sessionC.userId);
    await storeC2.sync();
    expect(storeC2.list().some((i) => i.vaultId === share.vaultId), "removed member's shared items are purged").toBe(false);
    expect(accountC2.roleFor(share.vaultId), "removed member lost the vault key/role").toBeNull();

    // Cards (0.7.0): a card seals at formatVersion 2 — the one plaintext signal the ZK
    // server holds — and the server's monotonic-fv guard refuses a forged downgrade put
    // (the 0.2.x card-strip rewrite pattern) with the card left intact.
    await storeA.save(null, { type: "card", name: "e2e Visa", card: { number: "4242424242424242", expMonth: "12", expYear: "2030", brand: "visa" } });
    const cardItem = storeA.list().find((i) => i.doc.name === "e2e Visa");
    expect(cardItem, "card item saved + applied locally").toBeDefined();
    const cardRow = (await clientA.sync(0)).items.find((i) => i.itemId === cardItem!.itemId);
    expect(cardRow?.formatVersion, "server row stores the card at formatVersion 2").toBe(2);

    // Forged downgrade: the SAME blob re-declared fv1 against the current rev. The server
    // never opens blobs — the guard compares the integers — so this is exactly the write
    // a card-stripping legacy client would emit.
    const forged = await clientA.push([
      {
        mutationId: crypto.randomUUID(),
        op: "put",
        itemId: cardRow!.itemId,
        vaultId: cardRow!.vaultId,
        baseItemRev: cardRow!.rev,
        item: { formatVersion: 1, attachmentIds: [], blob: cardRow!.blob! },
      },
    ]);
    expect(forged.results[0]?.status, "the fv downgrade is refused, not applied/conflicted").toBe("denied");

    await storeA.sync();
    const cardAfter = storeA.get(cardItem!.itemId);
    expect(isClosedDoc(cardAfter!.doc), "the store holds the card closed").toBe(true);
    expect(JSON.stringify({ ...cardAfter!.doc, name: "" }), "no card number in the closed form").not.toContain("4242424242424242");
    expect(storeA.openItem(cardItem!.itemId)?.doc.card?.number, "the card still decrypts with its number intact").toBe("4242424242424242");
    const rowAfter = (await clientA.sync(0)).items.find((i) => i.itemId === cardItem!.itemId);
    expect(rowAfter?.formatVersion, "the row is still fv2 after the refused write").toBe(2);
    expect(rowAfter?.rev, "the refused write did not bump the item rev").toBe(cardRow!.rev);

    const state: State = {
      email, password, userId: session.userId, personalVaultId: account.personalVaultId,
      tokens: { accessToken: session.accessToken, refreshToken: session.refreshToken },
      item1Id, item1MutationId: m1.mutationId,
    };
    writeFileSync(STATE, JSON.stringify(state));
  }, 30_000); // several real argon2id (64 MiB) derivations — well past vitest's 5 s default

  it.runIf(PHASE === "b")("phase B: after SIGKILL+restart, re-pushing the same mutationId is idempotent", async () => {
    const state: State = JSON.parse(readFileSync(STATE, "utf-8"));
    const client = new ApiClient(BASE!, state.tokens);

    // Server crashed mid-flight; client retries the SAME mutationId. Must not duplicate.
    await initSodium();
    const keys = await client.accountKeys();
    const account = await Account.unlock(state.userId, state.password, keys);
    const store = new VaultStore(client, account);
    await store.sync();
    await confirmPersonalOnce(store, account); // the post-crash process is a fresh device: it confirms its personal vault once

    // Re-encrypt the same item under the same itemId + mutationId and re-push.
    // Idempotency contract (spec 03 §5): the server replays the ORIGINAL result
    // verbatim — same status + same newItemRev — and does NOT create a second item.
    const retry = newPut(account, state.item1Id, { type: "login", name: "GitHub", login: { username: "jacob", password: "s3cret-e2e" } });
    retry.mutationId = state.item1MutationId; // the crash-retry uses the ORIGINAL id
    const resp = await client.push([retry]);
    expect(resp.results[0]?.status, "replay returns the original 'applied' result, not a re-execution").toBe("applied");

    await store.sync();
    const gh = store.list().filter((i) => i.doc.name === "GitHub");
    expect(gh.length, "exactly one GitHub item survived the crash — no duplicate from the retry").toBe(1);

    // And normal operation continues post-restart.
    await store.save(null, { type: "note", name: "post-crash note", notes: "still works" });
    await store.sync();
    expect(store.list().some((i) => i.doc.name === "post-crash note")).toBe(true);
  });

  it.runIf(PHASE === "c")("phase C: offline durable cache — A2 tripwire, offline unlock, torn-cache resync, queued-save flush", async () => {
    await initSodium();
    const state: State = JSON.parse(readFileSync(STATE, "utf-8"));
    const userId = state.userId;
    // A fixed distinctive literal (Math.random/Date are unavailable in some contexts) that
    // rides an item's plaintext name AND password — the cleartext canary the A2 scan hunts.
    const A2_SENTINEL = "A2-SENTINEL-7f3c9e1b2d4a4c5e-cleartext-canary";
    const DEAD_BASE = "http://127.0.0.1:1"; // closed loopback port ⇒ immediate ECONNREFUSED (transport error)

    // Fresh fake-indexeddb factory so no cross-run IDB residue bleeds into these drills.
    (globalThis as { indexedDB?: IDBFactory }).indexedDB = new FakeIDBFactory() as unknown as IDBFactory;

    // A live client + an account unlocked from the SERVER's accountKeys (models the S3 online
    // unlock that then caches the keys). Reuses the STATE user, surviving the phase-A SIGKILL.
    const live = new ApiClient(BASE!, state.tokens);
    const serverKeys = await live.accountKeys();
    const account = await Account.unlock(userId, state.password, serverKeys);
    const device = memoryClientState(); // ONE device across every store below (A9: the personal-wrap cache lives here)

    // ---- seed a sentinel item on the SERVER (idempotent within a run) ----
    {
      const seedCache = await openVaultCache(userId);
      const seedStore = new VaultStore(live, account, seedCache, device);
      await seedStore.hydrate();
      await seedStore.sync();
      await confirmPersonalOnce(seedStore, account); // a fresh device confirms its personal vault once
      if (!seedStore.list().some((i) => i.doc.name.includes(A2_SENTINEL))) {
        await seedStore.save(null, {
          type: "login",
          name: `A2 tripwire ${A2_SENTINEL}`,
          login: { username: "canary", password: A2_SENTINEL },
        });
        await seedStore.sync();
      }
      await seedCache.wipe(); // drop the DB so drill 1 repopulates a FRESH cache purely by pull
    }

    // ======================================================================
    // DRILL 1 — A2 ciphertext-only tripwire (THE load-bearing test). Pull the
    // sentinel item into a fresh cache via the real VaultStore, then scan every
    // stored value: the sentinel MUST be absent at rest yet present decrypted.
    // ======================================================================
    const scanCache = await openVaultCache(userId);
    const scanStore = new VaultStore(live, account, scanCache, device);
    await scanStore.hydrate();
    await scanStore.sync(); // pure pull → ciphertext envelopes/grants/vaults into scanCache
    await scanCache.setAccountKeys(serverKeys); // model the S3 cache-refresh (drill 2 reads it back)

    const decrypted = scanStore.list().find((i) => i.doc.name.includes(A2_SENTINEL));
    expect(decrypted, "A2: the sentinel item decrypts in memory after the pull").toBeDefined();
    const sentinelItemId = decrypted!.itemId;
    // NON-VACUOUS: the sentinel really is present in the DECRYPTED in-memory item (its name in the listed form,
    // its password in the item opened whole), so the ABSENT-at-rest assertion below is proving something real
    // round-tripped the cache.
    expect(
      JSON.stringify(decrypted!.doc).includes(A2_SENTINEL),
      "A2 PRESENT: sentinel IS in the decrypted in-memory item",
    ).toBe(true);
    expect(isClosedDoc(decrypted!.doc), "the listed item is held closed").toBe(true);
    expect(decrypted!.doc.login?.password, "the listed item holds no password").toBeUndefined();
    expect(scanStore.openItem(sentinelItemId)?.doc.login?.password, "A2 PRESENT: the decrypted password is the sentinel").toBe(A2_SENTINEL);
    // ABSENT: no stored value in ANY object store carries the sentinel in cleartext (raw or base64).
    const atRestHit = await scanCacheForSentinel(vaultDbName(userId), A2_SENTINEL);
    expect(
      atRestHit,
      `A2 ABSENT: sentinel must NOT appear in any stored cache value (hit at: ${atRestHit})`,
    ).toBeNull();

    // ======================================================================
    // DRILL 2 — offline hydrate + unlock round-trip. Build an account ONLY from the
    // CACHED keys + password, hydrate ONLY from the cache, server unreachable.
    // ======================================================================
    scanCache.close();
    const deadClient = new ApiClient(DEAD_BASE, state.tokens);
    const offlineCache = await openVaultCache(userId); // the SAME populated DB, reopened cold
    const cachedKeys = await offlineCache.accountKeys();
    expect(cachedKeys, "offline unlock: accountKeys served from the cache with NO server call").not.toBeNull();
    assertServerKdfParams(cachedKeys!.kdfParams); // C3 floor at cache-read (the unlock seam's gate)
    const offlineAccount = await Account.unlock(userId, state.password, cachedKeys!); // pure crypto — offline unlock
    const offlineStore = new VaultStore(deadClient, offlineAccount, offlineCache, device);
    await offlineStore.hydrate(); // rebuilds the working set from the cache; makes NO server call
    const offlineItem = offlineStore.list().find((i) => i.itemId === sentinelItemId);
    expect(offlineItem, "offline: the item is listable from the cache with the server unreachable").toBeDefined();
    expect(isClosedDoc(offlineItem!.doc), "offline: the listed item is held closed").toBe(true);
    expect(offlineItem!.doc.login?.password, "offline: the listed item holds no password").toBeUndefined();
    expect(offlineStore.openItem(sentinelItemId)?.doc.login?.password, "offline: it decrypts via the cached grant + envelope alone").toBe(A2_SENTINEL);
    // Prove the server is genuinely unreachable — the cache ALONE served the unlock.
    let offlineSyncThrew = false;
    try {
      await offlineStore.sync();
    } catch {
      offlineSyncThrew = true;
    }
    expect(offlineSyncThrew, "offline: a real sync() against the dead client fails (no successful server call)").toBe(true);
    offlineCache.close();

    // ======================================================================
    // DRILL 3 — torn-cache resync convergence. Corrupt the cache between sessions,
    // reopen against the LIVE server, and assert the coherence path DISCARDS the torn
    // cache and resyncs from 0 to a byte-identical item set (no partial-trust residue).
    // ======================================================================
    const goldCache = await openVaultCache(userId);
    const goldStore = new VaultStore(live, account, goldCache, device);
    await goldStore.hydrate();
    await goldStore.sync();
    const snapshot = (s: VaultStore): string =>
      JSON.stringify(
        s
          .list()
          .map((i) => ({ itemId: i.itemId, vaultId: i.vaultId, doc: i.doc }))
          .sort((a, b) => a.itemId.localeCompare(b.itemId)),
      );
    const golden = snapshot(goldStore);
    expect(goldStore.list().length, "pre-tear: the cache serves a non-empty item set").toBeGreaterThan(0);
    goldCache.close();

    const poison: WireItem = {
      itemId: "TORN-POISON-never-from-server",
      vaultId: "v-torn",
      rev: 1,
      createdAt: 0,
      updatedAt: 0,
      deleted: false,
      conflict: false,
      formatVersion: 1,
      attachmentIds: [],
      blob: "torn-not-real-ciphertext",
    };
    await tearCache(vaultDbName(userId), poison);

    const healedCache = await openVaultCache(userId); // §B.4 (i): foreign kv:userId ⇒ discard EVERY store
    const healedStore = new VaultStore(live, account, healedCache, device);
    await healedStore.hydrate(); // cold — the torn cache was discarded whole
    await healedStore.sync(); // resync from 0 against the live server
    expect(snapshot(healedStore), "torn-cache heal: the resynced item set is byte-identical to pre-tear").toBe(golden);
    expect(
      healedStore.list().some((i) => i.itemId.startsWith("TORN-POISON")),
      "torn-cache heal: the injected residue row was discarded, never partially trusted",
    ).toBe(false);
    expect(healedStore.list().length, "torn-cache heal: grants were re-fetched so items decrypt again").toBeGreaterThan(0);
    healedCache.close();

    // ======================================================================
    // DRILL 4 — offline queued save → reconnect flush (persist-gated, breaker #1).
    // The node env lacks navigator.storage.persisted; stub it to report GRANTED, else skip.
    // ======================================================================
    let drill4 = "skipped(no-persist-stub)";
    let persistStubbed = false;
    try {
      Object.defineProperty(globalThis, "navigator", {
        configurable: true,
        value: { userAgent: "node-e2e", storage: { persisted: async () => true, estimate: async () => ({ usage: 0, quota: 1e9 }) } },
      });
      persistStubbed = (await navigator.storage.persisted()) === true;
    } catch (e) {
      console.warn(`phase C drill 4: could not stub navigator.storage.persisted — skipping (${(e as Error).message})`);
    }
    if (persistStubbed) {
      const q4Client = new ApiClient(BASE!, state.tokens);
      const q4Cache = await openVaultCache(userId);
      const q4Store = new VaultStore(q4Client, account, q4Cache, device);
      await q4Store.hydrate();
      await q4Store.sync();

      // Go offline (flip the client's baseUrl to the dead port) and save — persistence granted
      // ⇒ success-as-QUEUED, not push-or-throw.
      q4Client.baseUrl = DEAD_BASE;
      const noteName = `offline-queued-${A2_SENTINEL}-note`;
      await q4Store.save(null, { type: "note", name: noteName, notes: "written while offline" });
      const pendingRows = await q4Cache.pending();
      expect(pendingRows.length, "offline save: exactly one durable queue row").toBe(1);
      const queuedMutation = pendingRows[0]!; // stable mutationId — captured before the flush
      expect(await q4Store.queuedMutationCount(), "offline save: one unsynced mutation").toBe(1);
      const optimistic = q4Store.list().find((i) => i.doc.name === noteName);
      expect(optimistic, "offline save: the item renders optimistically").toBeDefined();
      expect(q4Store.hasPendingSync(optimistic!.itemId), "offline save: carries a pending-sync mark").toBe(true);

      // Reconnect + flush — the queued mutation drains with its STABLE mutationId.
      q4Client.baseUrl = BASE!;
      await q4Store.sync();
      expect(await q4Store.queuedMutationCount(), "reconnect flush: the queue drained").toBe(0);
      expect(q4Store.hasPendingSync(optimistic!.itemId), "reconnect flush: no longer pending sync").toBe(false);

      // SAME mutationId is idempotent: re-pushing converges — the original result replays, no dup.
      const replay = await live.push([queuedMutation]);
      expect(["applied", "duplicate"].includes(replay.results[0]?.status ?? ""), "reconnect flush: replayed mutationId is idempotent").toBe(true);
      const verifyStore = new VaultStore(live, account, new NullCache(), device);
      await verifyStore.sync();
      expect(verifyStore.list().filter((i) => i.doc.name === noteName).length, "reconnect flush: server converged on exactly ONE item").toBe(1);
      q4Cache.close();
      drill4 = "ran(queued→flushed idempotent)";
    }

    // ======================================================================
    // DRILL 5 — wipe/close mid-queue must REFUSE-NOT-DEGRADE, never silent-success
    // With the durable-queue path ARMED (persistence
    // granted), force-close the live cache mid-session (models a sibling-tab wipe /
    // browser-forced close: durable lingers true, every write no-ops §D.2a). A save()
    // while ONLINE must do the REAL send (verifiable enqueue reports the row did not
    // land → demote → direct flushChunk); it must never report success for a write that
    // was neither pushed nor durably queued.
    // ======================================================================
    let drill5 = "skipped(no-persist-stub)";
    if (persistStubbed) {
      const q5Client = new ApiClient(BASE!, state.tokens);
      const q5Cache = await openVaultCache(userId);
      const q5Store = new VaultStore(q5Client, account, q5Cache, device);
      await q5Store.hydrate();
      await q5Store.sync();

      // Force-close the live handle mid-session — the black-hole precondition.
      q5Cache.close();

      const bhName = `forceclose-online-${A2_SENTINEL}-note`;
      // MUST resolve by doing the real send (never throw here — we are online), and MUST NOT
      // silently swallow: a fresh store syncing from the server must SEE the item.
      await q5Store.save(null, { type: "note", name: bhName, notes: "written after a mid-session cache close" });
      expect(q5Store.cacheDurable, "force-close: the store demoted the dead cache to NullCache").toBe(false);

      const verify5 = new VaultStore(live, account, new NullCache(), device);
      await verify5.sync();
      expect(
        verify5.list().filter((i) => i.doc.name === bhName).length,
        "force-close mid-queue online: the save did the REAL send — never a silent black hole",
      ).toBe(1);
      drill5 = "ran(forceclose→real-send,no-blackhole)";
    }

    // Loud, grep-able completion marker for the harness log (proves the drills executed).
    console.log(`PHASE-C-DRILLS-COMPLETE a2=absent+present offlineUnlock=ok tornResync=byte-identical queuedFlush=${drill4} forceCloseRefuse=${drill5}`);
  }, 120_000);
});
