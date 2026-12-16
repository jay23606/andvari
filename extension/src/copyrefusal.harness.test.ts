// node --test. How the worker settles a held conflict copy the server refuses, decided by the refusal's error code,
// through the real background.ts and the copy rig's server (testing/copyfilesrig.ts):
// - refused for good (the copy put rejected item_too_large, item_attachment_quota, too_many_attachments or
//   attachment_mismatch, or answered 400 bad_request): given up once, said once with the line that the copy could not be
//   saved and the change is still in the item's history, its record removed, never sent again, also after the lift;
// - the copy put rejected for any other reason (item_purged, its id deleted forever, or a reason the extension does not
//   know): given up once and said once in the same way; only quota_exceeded waits, and unknown_attachment and
//   no_write_grant settle as below;
// - an upload answered attachment_too_large, or a 413 whose code is not quota_exceeded: given up at once, said once;
// - no_write_grant on the put or an upload, or the put answered denied (each can mean the account lost the vault): given
//   up at the next run, the form picked by the vault then;
// - unknown_attachment: every file is uploaded again once, and the second such answer gives the copy up;
// - a refusal that can pass (quota_exceeded, 429, a 5xx, a 401, no answer): the copy keeps waiting, unsaid, and lands
//   after the lift; a 403 no_grant waits while the vault is still granted, and once a pull shows the vault gone the copy
//   is given up with the vault-gone form;
// - the form of a give-up, picked by the vault as the next pull shows it: still granted (readers included), the form that
//   points to the item's history; no longer granted, the vault-gone form;
// - while a waiting copy's last refusal is quota_exceeded, its status carries the storage-full form for the popup's
//   second line (YOURS for the personal vault or a vault this account owns, THEIRS otherwise), kept in its sealed record;
//   never on the save's toast; gone once the copy lands or waits for another reason.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { settle, signedInWorld } from "./testing/bgharness.ts";
import { CopyRig, ELSEWHERE_NOTES, ELSEWHERE_PW, ITEM_NAME, PASSPORT, PASSPORT_NAME, RECEIPT, RECEIPT_NAME, SAVED_HERE_PW, SITE, TAB, type Doc, type Mutation } from "./testing/copyfilesrig.ts";
import { copyNoticeLine, copyNoticeLines, copyStorageFullLine } from "./saveoffer.ts";
import * as T from "./copy.ts";
import type { CopyToast, CopyWaits } from "./messages.ts";

type Notice = { copyId: string; kind: "save" | "totp"; itemName: string; fileNames: (string | null)[]; dropped?: "reader" | "gone" | "unreadable" | "refused" };
type Status = { conflictCopiesWaiting?: number; copyNotices?: Notice[]; copiesWaiting?: CopyWaits[] };

const status = async (rig: CopyRig): Promise<Status> => (await rig.w.popup({ type: "status" })) as Status;
const heldNames = (rig: CopyRig): string[] => [...rig.made.world.trusted().keys()].filter((k: string) => k.includes("conflictCopy:"));
/** The line said once a copy is given up while its vault is still open to this account: it could not be saved, and the
 *  change is still in the item's history. */
const givenUp = copyNoticeLine({ kind: "save", itemName: ITEM_NAME, fileNames: [], dropped: "refused" });

/** The clash: the other device adds the receipt and changes the text; a password captured here is saved from the older
 *  revision, so the worker holds a copy of the other version and sends it. Answers the save's own answer. */
async function clash(rig: CopyRig): Promise<{ ok: boolean; copyToast?: CopyToast }> {
  const receipt = rig.file(rig.x, RECEIPT_NAME, RECEIPT);
  const doc: Doc = { type: "login", name: ITEM_NAME, notes: ELSEWHERE_NOTES, login: { username: "alice", password: ELSEWHERE_PW, uris: [SITE] }, attachments: [rig.passport!, receipt] };
  rig.write(rig.x, doc);
  await rig.w.page({ type: "capturedCredential", username: "alice", password: SAVED_HERE_PW }, TAB, SITE);
  const offer = (await rig.w.page({ type: "pendingSave" }, TAB, SITE))?.pending;
  const answer = await rig.w.page({ type: "resolvePendingSave", action: "save", offerSeq: offer?.offerSeq }, TAB, SITE);
  await settle(80);
  return answer;
}

/** Given up: nothing waits, the line is said once and a dismiss removes it, nothing of the copy stays at rest, and no
 *  put of it is sent again, also once the server would take it. */
async function givenUpOnce(rig: CopyRig, why: string): Promise<void> {
  const s = await status(rig);
  assert.equal(s.conflictCopiesWaiting, 0, `${why}: nothing of the copy waits`);
  assert.deepEqual(copyNoticeLines(s.copyNotices), [givenUp], `${why}: said once, the copy could not be saved and the change is in the history`);
  const puts = rig.copyPuts().length;
  await rig.w.popup({ type: "dismissCopyNotices", copyIds: s.copyNotices!.map((n) => n.copyId) });
  rig.refuseRow = null;
  rig.refusePush = null;
  rig.lift();
  await rig.sync(2);
  const after = await status(rig);
  assert.deepEqual(after.copyNotices, [], `${why}: and never said again`);
  assert.equal(after.conflictCopiesWaiting, 0, `${why}: and nothing waits after`);
  assert.deepEqual(heldNames(rig), [], `${why}: nothing of it stays at rest`);
  assert.equal(rig.copyPuts().length, puts, `${why}: no put of the copy is sent again: ${rig.trail.join(" ")}`);
  assert.equal(rig.others().length, 0, `${why}: and no copy appears`);
}

for (const reason of ["item_too_large", "item_attachment_quota", "too_many_attachments", "attachment_mismatch"]) {
  test(`a copy put rejected ${reason} is given up at once and said once; it is never sent again`, async () => {
    const rig = await CopyRig.make();
    try {
      rig.refuseRow = (m) => (m.itemId !== rig.x ? reason : null);
      await clash(rig);
      assert.equal(rig.copyPuts().length, 1, "the copy put was sent once");
      await givenUpOnce(rig, reason);
    } finally {
      rig.dispose();
    }
  });
}

// Would catch: a copy put rejected for a reason outside the named ones taken as a refusal that can pass, so the copy is
// downloaded, uploaded and refused again at every resync for good, under the line that says it is still being saved.
for (const [reason, what] of [
  ["item_purged", "item_purged (its id deleted forever)"],
  ["a_reason_not_known_here", "for a reason the extension does not know"],
] as const) {
  test(`a copy put rejected ${what} is given up at once and said once; it is never sent again`, async () => {
    const rig = await CopyRig.make();
    try {
      rig.refuseRow = (m) => (m.itemId !== rig.x ? reason : null);
      await clash(rig);
      assert.equal(rig.copyPuts().length, 1, "the copy put was sent once");
      await givenUpOnce(rig, reason);
    } finally {
      rig.dispose();
    }
  });
}

test("a copy put answered 400 bad_request (its own request) is given up at once and said once", async () => {
  const rig = await CopyRig.make();
  try {
    rig.refusePush = (ms) => (ms.some((m) => m.itemId !== rig.x) ? [400, "bad_request"] : null);
    await clash(rig);
    await givenUpOnce(rig, "400 bad_request");
  } finally {
    rig.dispose();
  }
});

test("a copy put rejected no_write_grant waits for the next run, which gives it up with the form its vault takes then", async () => {
  const rig = await CopyRig.make();
  try {
    rig.refuseRow = (m) => (m.itemId !== rig.x ? "no_write_grant" : null);
    await clash(rig);
    assert.deepEqual((await status(rig)).copyNotices, [], "nothing said before the next pull shows the vault");
    await rig.sync(1);
    await givenUpOnce(rig, "no_write_grant, the personal vault still open");
  } finally {
    rig.dispose();
  }
});

test("unknown_attachment: every file is uploaded again once; the second such answer gives the copy up", async () => {
  const rig = await CopyRig.make();
  try {
    rig.refuseRow = (m) => (m.itemId !== rig.x ? "unknown_attachment" : null);
    await clash(rig);
    let s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the first answer: the copy waits");
    assert.deepEqual(s.copyNotices, [], "and nothing is said");
    const uploads = rig.trail.filter((t) => t.startsWith("upload:") || t.startsWith("refused-upload:")).length;
    await rig.sync(1);
    assert.ok(rig.trail.filter((t) => t.startsWith("upload:") || t.startsWith("refused-upload:")).length > uploads, `the files went again: ${rig.trail.join(" ")}`);
    assert.equal(rig.copyPuts().length, 2, "the copy put went twice");
    await givenUpOnce(rig, "unknown_attachment after its one re-upload");
  } finally {
    rig.dispose();
  }
});

const waits: [string, (rig: CopyRig) => void][] = [
  ["the copy put rejected quota_exceeded", (rig) => void (rig.refuseRow = (m) => (m.itemId !== rig.x ? "quota_exceeded" : null))],
  ["a 413 that names quota_exceeded", (rig) => void (rig.refusePush = (ms) => (ms.some((m) => m.itemId !== rig.x) ? [413, "quota_exceeded"] : null))],
  ["429", (rig) => void (rig.refusePush = (ms) => (ms.some((m) => m.itemId !== rig.x) ? [429, "rate_limited"] : null))],
  ["503", (rig) => void (rig.refusePush = (ms) => (ms.some((m) => m.itemId !== rig.x) ? [503, "unavailable"] : null))],
];
for (const [what, arm] of waits) {
  test(`${what}: the copy keeps waiting, unsaid, and lands once the server takes it`, async () => {
    const rig = await CopyRig.make();
    try {
      arm(rig);
      await clash(rig);
      await rig.sync(1);
      const s = await status(rig);
      assert.equal(s.conflictCopiesWaiting, 1, `${what}: the copy waits`);
      assert.deepEqual(s.copyNotices, [], `${what}: nothing is said`);
      rig.refuseRow = null;
      rig.refusePush = null;
      await rig.sync(1);
      assert.equal(rig.others().length, 1, `${what}: landed once the server takes it: ${rig.trail.join(" ")}`);
      assert.equal((await status(rig)).conflictCopiesWaiting, 0, `${what}: nothing waits after`);
    } finally {
      rig.dispose();
    }
  });
}

const answer = (status: number, body: unknown): Response => new Response(JSON.stringify(body), { status, headers: { "content-type": "application/json" } });
const copyIn = (rig: CopyRig, ms: Mutation[]): boolean => ms.some((m) => m.itemId !== rig.x);

/** A switch of the test's own, for answers the rig has none for; rig.lift() turns it off with the rig's. */
function switchOf(rig: CopyRig): { on: boolean } {
  const sw = { on: true };
  const lift = rig.lift.bind(rig);
  rig.lift = () => {
    sw.on = false;
    lift();
  };
  return sw;
}

/** In front of the rig's routes: the copy's uploads answered [upload] (status, code), or the copy's put given no answer
 *  at all ([putUnanswered]: the request never reaches the server). [refresh]: the token refresh answered with the
 *  account's pair, as the real server renews it (the harness has no refresh route); never switched off. */
function answerCopyFetch(rig: CopyRig, how: { upload?: [number, string]; putUnanswered?: boolean; refresh?: boolean }): void {
  const sw = switchOf(rig);
  const inner = globalThis.fetch;
  const origin = rig.made.server.origin as string;
  globalThis.fetch = (async (input: string | URL | Request, init: RequestInit = {}) => {
    const url = new URL(typeof input === "string" ? input : input instanceof URL ? input.href : input.url);
    const method = (init.method ?? (input instanceof Request ? input.method : "GET")).toUpperCase();
    if (how.refresh === true && url.origin === origin && method === "POST" && url.pathname === "/api/v1/auth/refresh") {
      rig.trail.push("refreshed");
      return answer(200, { accessToken: `at-${rig.acct.userId}`, refreshToken: `rt-${rig.acct.userId}` });
    }
    if (sw.on && url.origin === origin && method === "POST") {
      const up = /^\/api\/v1\/attachments\/([0-9a-f-]{36})$/.exec(url.pathname);
      if (up !== null && how.upload !== undefined && url.searchParams.get("itemId") !== rig.x) {
        rig.trail.push(`refused-upload:${up[1]}:${how.upload[1]}`);
        return answer(how.upload[0], { error: how.upload[1], message: how.upload[1] });
      }
      if (url.pathname === "/api/v1/sync/push" && how.putUnanswered === true && typeof init.body === "string" && copyIn(rig, JSON.parse(init.body).mutations as Mutation[])) {
        rig.trail.push("push-unanswered");
        throw new TypeError("fetch failed");
      }
    }
    return inner(input as string, init);
  }) as typeof fetch;
}

/** The copy's put answered with the row status [status] (such as denied), which the rig's switches never give; nothing of
 *  it applied. */
function answerCopyRow(rig: CopyRig, status: string): void {
  const sw = switchOf(rig);
  const inner = rig.made.server.override;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    const ms = (body?.mutations ?? []) as Mutation[];
    if (!sw.on || m !== "POST" || path !== "/api/v1/sync/push" || rig.made.server.account(headers?.authorization) === null || !copyIn(rig, ms)) return inner(m, path, body, headers);
    rig.sent.push(...structuredClone(ms));
    for (const x of ms) rig.trail.push(`${x.op}:${x.itemId}:${status}`);
    return answer(200, { rev: rig.acct.rev, results: ms.map((x) => ({ mutationId: x.mutationId, status })) });
  };
}

/** A signed-in worker whose login "shop" (with PASSPORT) lives in a shared vault this account writes in, with the copy
 *  rig's server rules; the rig's vault is that shared vault. [vaultOf] adds that vault to the account: by default one
 *  someone else owns, shared with this account as a writer. */
async function sharedRig(vaultOf: (acct: any) => string = (acct) => acct.addSharedVault({ role: "writer" })): Promise<{ rig: CopyRig; v: string }> {
  const rig = new CopyRig();
  let v = "";
  rig.made = await signedInWorld({
    setup: ({ acct }: any) => {
      rig.acct = acct;
      v = vaultOf(acct);
      rig.vaultId = v;
      rig.vk = acct.vaultKeys.get(v);
      rig.rows = acct.items;
      rig.x = crypto.randomUUID();
      rig.passport = rig.file(rig.x, PASSPORT_NAME, PASSPORT);
      rig.write(rig.x, { type: "login", name: ITEM_NAME, login: { username: "alice", password: "shop-before", uris: [SITE] }, attachments: [rig.passport] }, 1);
    },
  });
  rig.w = rig.made.w;
  const r = rig as any;
  rig.made.server.override = (m: string, path: string, body: any, headers: any) => {
    if (m !== "POST" || path !== "/api/v1/sync/push") return null;
    if (rig.made.server.account(headers?.authorization) === null) return null;
    return r.push(body.mutations);
  };
  r.wrapFetch();
  await settle(80);
  return { rig, v };
}

/** As sharedRig, the shared vault one this account OWNS (its grant is the owner's). */
const ownedRig = (): Promise<{ rig: CopyRig; v: string }> => sharedRig((acct) => acct.addOwnedSharedVault());

/** The shared vault [v] no longer granted to this account: the next pull shows it gone. */
function vaultGone(rig: CopyRig, v: string): void {
  rig.acct.grants = rig.acct.grants.filter((g: { vaultId: string }) => g.vaultId !== v);
  rig.acct.vaultKeys.delete(v);
}

const goneLine = T.COPY_DROPPED_GONE.replace("{0}", ITEM_NAME);

// Would catch a denied put taken as a wait (sent again on every run) or given up before the next pull picks the form.
test("a copy put answered denied waits for the next run, which gives it up with the form its vault takes then", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyRow(rig, "denied");
    await clash(rig);
    assert.equal(rig.copyPuts().length, 1, "the copy put was sent once");
    assert.deepEqual((await status(rig)).copyNotices, [], "nothing said before the next pull shows the vault");
    await rig.sync(1);
    await givenUpOnce(rig, "denied, the personal vault still open");
  } finally {
    rig.dispose();
  }
});

// Would catch a 413 read by its status as storage full (the copy waiting for ever), or the file sent again.
test("an upload of the copy answered 413 with a code other than quota_exceeded is given up at once and said once", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyFetch(rig, { upload: [413, "payload_too_large"] });
    await clash(rig);
    assert.ok(rig.trail.some((t) => t.startsWith("refused-upload:")), `an upload of the copy was refused: ${rig.trail.join(" ")}`);
    assert.equal(rig.copyPuts().length, 0, "the copy put is never sent");
    await givenUpOnce(rig, "413 payload_too_large on an upload");
  } finally {
    rig.dispose();
  }
});

// Would catch the server's own refusal of a file's size taken as a wait.
test("an upload of the copy answered attachment_too_large is given up at once and said once", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyFetch(rig, { upload: [413, "attachment_too_large"] });
    await clash(rig);
    assert.ok(rig.trail.some((t) => t.endsWith(":attachment_too_large")), `an upload of the copy was refused: ${rig.trail.join(" ")}`);
    assert.equal(rig.copyPuts().length, 0, "the copy put is never sent");
    await givenUpOnce(rig, "attachment_too_large on an upload");
  } finally {
    rig.dispose();
  }
});

// Would catch an upload's no_write_grant taken as a wait, or given up before the next pull picks the form.
test("an upload of the copy answered no_write_grant waits for the next run, which gives it up with the form its vault takes then", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyFetch(rig, { upload: [403, "no_write_grant"] });
    await clash(rig);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the copy waits for the next run");
    assert.deepEqual(s.copyNotices, [], "nothing said before the next pull shows the vault");
    assert.equal(rig.copyPuts().length, 0, "the copy put is never sent");
    await rig.sync(1);
    await givenUpOnce(rig, "no_write_grant on an upload, the personal vault still open");
  } finally {
    rig.dispose();
  }
});

// Would catch a lost answer read as a refusal (the copy given up or dropped) or the copy never sent again.
test("the copy put given no answer: the copy keeps waiting, unsaid, its record kept, and lands once the server answers", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyFetch(rig, { putUnanswered: true });
    await clash(rig);
    await rig.sync(1);
    assert.ok(rig.trail.includes("push-unanswered"), `the copy put went unanswered: ${rig.trail.join(" ")}`);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the copy waits");
    assert.deepEqual(s.copyNotices, [], "nothing is said");
    assert.equal(heldNames(rig).length, 1, "its record is kept");
    rig.lift();
    await rig.sync(1);
    assert.equal(rig.others().length, 1, `landed once the server answers: ${rig.trail.join(" ")}`);
    assert.equal((await status(rig)).conflictCopiesWaiting, 0, "nothing waits after");
  } finally {
    rig.dispose();
  }
});

// Would catch a 401 on the copy put read as a refusal for good, or as the end of the session.
test("the copy put answered 401: the copy keeps waiting, unsaid, its record kept, and lands once the server takes it", async () => {
  const rig = await CopyRig.make();
  try {
    answerCopyFetch(rig, { refresh: true });
    rig.refusePush = (ms) => (copyIn(rig, ms) ? [401, "unauthorized"] : null);
    await clash(rig);
    await rig.sync(1);
    assert.ok(rig.trail.includes("push-refused:401") && rig.trail.includes("refreshed"), `the copy put was answered 401, and again after a renewal: ${rig.trail.join(" ")}`);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the copy waits");
    assert.deepEqual(s.copyNotices, [], "nothing is said");
    assert.equal(heldNames(rig).length, 1, "its record is kept");
    rig.lift();
    await rig.sync(1);
    assert.equal(rig.others().length, 1, `landed once the server takes it: ${rig.trail.join(" ")}`);
    assert.equal((await status(rig)).conflictCopiesWaiting, 0, "nothing waits after");
  } finally {
    rig.dispose();
  }
});

// Would catch a 403 no_grant on the put given up while the vault is still granted, or a copy left waiting for ever once
// the vault is gone.
test("the copy put answered 403 no_grant waits, unsaid, while the vault is still granted; once a pull shows the vault gone it is given up with the vault-gone form", async () => {
  const { rig, v } = await sharedRig();
  try {
    rig.refusePush = (ms) => (copyIn(rig, ms) ? [403, "no_grant"] : null);
    await clash(rig);
    await rig.sync(1);
    assert.ok(rig.trail.includes("push-refused:403"), `the copy put was answered 403: ${rig.trail.join(" ")}`);
    let s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 1, "the copy waits while the vault is still granted");
    assert.deepEqual(s.copyNotices, [], "nothing is said");
    assert.equal(heldNames(rig).length, 1, "its record is kept");
    vaultGone(rig, v);
    await rig.sync(1);
    s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up once a pull shows the vault gone");
    assert.deepEqual(copyNoticeLines(s.copyNotices), [goneLine], "said with the vault-gone form");
    assert.equal(rig.others().length, 0, "and no copy appears");
  } finally {
    rig.dispose();
  }
});

// Would catch a copy refused for good in a vault this account now only reads said with the vault-gone form: a reader
// can still open the item's history.
test("refused for good while the vault is still granted, now reader-only: given up with the form that points to the item's history", async () => {
  const { rig, v } = await sharedRig();
  try {
    rig.refuseRow = (m) => (m.itemId !== rig.x ? "no_write_grant" : null);
    await clash(rig);
    assert.deepEqual((await status(rig)).copyNotices, [], "nothing said before the next pull shows the vault");
    rig.acct.addLogEntry(v, "role", "reader");
    await rig.sync(2);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.deepEqual(copyNoticeLines(s.copyNotices), [givenUp], "said with the form that points to the item's history");
    assert.equal(rig.others().length, 0, "and no copy appears");
  } finally {
    rig.dispose();
  }
});

// Would catch a copy refused for good in a vault this account no longer has said with the history pointer: a
// non-member cannot open the item's history.
test("refused for good and the vault no longer granted: given up with the vault-gone form", async () => {
  const { rig, v } = await sharedRig();
  try {
    rig.refuseRow = (m) => (m.itemId !== rig.x ? "no_write_grant" : null);
    await clash(rig);
    assert.deepEqual((await status(rig)).copyNotices, [], "nothing said before the next pull shows the vault");
    vaultGone(rig, v);
    await rig.sync(1);
    const s = await status(rig);
    assert.equal(s.conflictCopiesWaiting, 0, "given up");
    assert.deepEqual(copyNoticeLines(s.copyNotices), [goneLine], "said with the vault-gone form");
    assert.equal(rig.others().length, 0, "and no copy appears");
  } finally {
    rig.dispose();
  }
});

/** The one waiting copy's storage-full line as the popup draws it from the status answer, or null. */
async function storageLine(rig: CopyRig): Promise<string | null> {
  const waiting = (await status(rig)).copiesWaiting ?? [];
  assert.equal(waiting.length, 1, `one copy waits: ${JSON.stringify(waiting)}`);
  return copyStorageFullLine(waiting[0]!);
}

const quotaFull = (rig: CopyRig) => void (rig.refuseRow = (m) => (m.itemId !== rig.x ? "quota_exceeded" : null));

// Would catch the storage-full reason not kept (the line never shown, or lost at a worker restart), the wrong form for
// the personal vault, the reason told to the page's toast, or the line left standing once the copy landed.
test("storage full in the personal vault: the popup's YOURS line under the waiting line, kept sealed, never on the toast; gone once the copy lands", async () => {
  const rig = await CopyRig.make();
  try {
    quotaFull(rig);
    const answer = await clash(rig);
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "the toast is told only that the copy waits");
    assert.equal(await storageLine(rig), T.COPY_WAITS_STORAGE_FULL_YOURS, "the YOURS form");
    await rig.restartWorker();
    assert.equal(await storageLine(rig), T.COPY_WAITS_STORAGE_FULL_YOURS, "kept in the sealed record, past a worker restart");
    rig.lift();
    await rig.sync(1);
    assert.equal(rig.others().length, 1, `landed: ${rig.trail.join(" ")}`);
    assert.deepEqual((await status(rig)).copiesWaiting, [], "nothing waits, so no line is said");
  } finally {
    rig.dispose();
  }
});

// Would catch the YOURS form for a vault someone else owns, or the line kept once the copy waits for another reason.
test("storage full in a shared vault someone else owns: the THEIRS line; gone once the copy waits for another reason", async () => {
  const { rig } = await sharedRig();
  try {
    quotaFull(rig);
    await clash(rig);
    assert.equal(await storageLine(rig), T.COPY_WAITS_STORAGE_FULL_THEIRS, "the THEIRS form");
    rig.refuseRow = null;
    rig.refusePush = (ms) => (copyIn(rig, ms) ? [503, "unavailable"] : null);
    await rig.sync(1);
    assert.ok(rig.trail.includes("push-refused:503"), `the next try was answered 503: ${rig.trail.join(" ")}`);
    assert.equal(await storageLine(rig), null, "still waiting, for another reason now: no storage-full line");
  } finally {
    rig.dispose();
  }
});

// Would catch the THEIRS form for a shared vault this account owns, as a pick by personal vault or not alone would give
// it (the limit is the vault owner's, and that is this account), or the reason told to the page's toast.
test("storage full in a shared vault this account owns: the YOURS line, as for the personal vault, never on the toast", async () => {
  const { rig } = await ownedRig();
  try {
    quotaFull(rig);
    const answer = await clash(rig);
    assert.deepEqual(answer.copyToast, { state: "waits", inMemoryOnly: false }, "the toast is told only that the copy waits");
    assert.equal(await storageLine(rig), T.COPY_WAITS_STORAGE_FULL_YOURS, "the YOURS form");
  } finally {
    rig.dispose();
  }
});
