import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from "vitest";
import { ApiError } from "../api/client";
import type { ItemDoc, WireItem } from "../api/types";
import { fromUtf8, toB64, utf8 } from "../crypto/bytes";
import { randomBytes } from "../crypto/provider";
import { initSodium } from "../crypto/sodium";
import {
  COPY_GIVEN_UP_FLAGGED_GONE_ONE,
  COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN,
  COPY_GIVEN_UP_OWED_ONE,
  COPY_GIVEN_UP_OWED_PAGE_ONE,
  COPY_GIVEN_UP_OWED_UNKNOWN,
  fill,
  GIVEN_UP_REMOVED_ONE,
  GIVEN_UP_SIGN_OUT_ONE,
  GIVEN_UP_STAY_ONE,
  HELD_KEPT_UNSAVED,
  HELD_REMOVE_CONFIRM,
  HELD_REMOVE_GIVEN_UP_ONE,
} from "../ui/copy";
import { copiesOwedAtEnd } from "../ui/opensession";
import { applyOrgOfflineCachePolicy, removeStoppedCopy, wipeVaultCache } from "../ui/session";
import { keptChangesLine, lostChangesLine } from "../ui/sessionend";
import { heldRemoveConfirm } from "../ui/Sharing";
import { signOutAsk } from "../ui/SignOutLink";
import { conflictCopyBody } from "../ui/Vault";
import { forgetServerAsk } from "../ui/Welcome";
import { BASE_DOC, conflictFamily, type ConflictFamily, PASSPORT, refFor, reopenBob, settle, WINNING_DOC } from "./conflictfiles.testkit";
import { BOB, browser, type Browser } from "./fakesyncserver.testkit";
import { heldCopiesAtRest, openVaultCache, owedCopyRowsAtRest, readWaiting } from "./idbcache";
import { webLocks, webStorage } from "./policywipe-held.testkit";
import { copiesGivenUpOnlyInPage, givenUpKeptWithHolds, HOLDING_MS } from "./store";

/**
 * The copy this browser owes of a newer version it holds, where that version names a file and the server refuses the
 * copy for good, on a server that keeps no history of that version (restored from a backup): the copy is given up, and
 * the version is never dropped for it. It stays held, marked given up (with the offline copy, in the copy, so a later
 * page knows it), nothing sends it again and no clear of the item's flag is sent; the line says that the version could
 * not be saved as a copy and where it stays. Where the item's vault leaves the account, the version goes into the
 * holding area with the vault and shares its days there. Over the real VaultStore, on the fake server of
 * conflictfiles.testkit.ts, which keeps the real server's rules for files and conflicts.
 */

beforeAll(async () => {
  await initSodium();
});
beforeEach(() => {
  vi.stubGlobal("localStorage", webStorage());
  vi.stubGlobal("sessionStorage", webStorage());
  vi.spyOn(console, "warn").mockImplementation(() => undefined);
});
afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const GIVEN_UP = "conflict-copy-given-up";

/** What the server saw of the copy after the rig was set: the copy puts it refused, and where its trail stood. */
interface Seen {
  copyPuts: number;
  trailAt: number;
}

/**
 * The family's item with one file: Alice saves it, Bob takes it and saves two newer versions of it, each naming the same
 * file; then the server, restored from a backup, serves the first version again as the live row with the conflict flag
 * and keeps no history of the newer ones. Bob's browser holds the newer version, so it owes the copy. Every put of a new
 * item in the vault (the copy) is refused for good and counted; [uploadsFail]: every upload of the copy's file fails
 * with a fault first, so the copy's job waits.
 */
async function owedWithAFile(durable: boolean, uploadsFail = false): Promise<{ f: ConflictFamily; x: string; seen: Seen }> {
  const f = await conflictFamily({ durable });
  const ref = refFor(PASSPORT);
  await f.alice.store.save(null, { ...BASE_DOC, attachments: [ref] }, [{ id: ref.id, data: PASSPORT.bytes() }], undefined, f.vaultId);
  const x = f.alice.store.list().find((i) => i.doc.name === BASE_DOC.name)!.itemId;
  await f.bob.store.sync();
  expect(f.bob.store.get(x), "rig: Bob's browser holds the item").toBeDefined();
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "second" }, [], undefined, f.vaultId);
  await f.bob.store.save(x, { ...WINNING_DOC, attachments: [ref], notes: "third" }, [], undefined, f.vaultId);
  const live = f.server.items.get(x)!;
  const kept = f.server.versions.get(x) ?? [];
  const first = kept.reduce((a, b) => (b.rev < a.rev ? b : a));
  const rev = ++f.server.rev;
  f.server.versions.set(x, []);
  f.server.items.set(x, { ...live, rev, updatedAt: rev, conflict: true, formatVersion: first.formatVersion, blob: first.blob, attachmentIds: [ref.id] });
  f.server.keepsTrash = true;
  const seen: Seen = { copyPuts: 0, trailAt: f.server.trail.length };
  f.server.refuseRowFor = (m) => {
    if (m.op !== "put" || m.itemId === x || m.baseItemRev !== 0) return null;
    seen.copyPuts++;
    return "item_attachment_quota";
  };
  if (uploadsFail) f.server.refuseUpload = (itemId) => (itemId !== x ? new ApiError(500, "internal", "internal") : null);
  return { f, x, seen };
}

/** The version [b] holds as the source of the copy it owes for [x], opened; null where none is held. */
function heldVersion(b: Browser, x: string): ItemDoc | null {
  const s = b.store.copySourceOf(x);
  if (s === null) return null;
  return b.account.decryptItem({ itemId: s.itemId, vaultId: s.vaultId, rev: 0, createdAt: 0, updatedAt: 0, deleted: false, conflict: false, formatVersion: s.formatVersion, attachmentIds: [], blob: s.blob });
}

/** The words of each given-up notice [b] holds. */
const givenUpSaid = (b: Browser): string[] => b.store.notices().filter((n) => n.kind === GIVEN_UP).map((n) => conflictCopyBody(n));

/** The marks of the owed copies at rest in Bob's copy, by state. */
async function markStates(): Promise<string[]> {
  const rows = await owedCopyRowsAtRest(BOB);
  return [...(rows?.marks.values() ?? [])].map((m) => m.state);
}

/**
 * Nothing of the copy left the browser since [mark]: no copy put, no upload, and no put of the item (its flag's clear),
 * so the flag is as it was then. Alice's own browser clears the flag where it syncs (the server keeps no history of the
 * version for a copy of its own), which is not Bob's to say: the flag is compared with what it was at [mark].
 */
function nothingSentSince(f: ConflictFamily, x: string, seen: Seen, mark: { copyPuts: number; trail: number; flag: boolean }, why: string): void {
  expect(seen.copyPuts, `no put of the copy (${why})`).toBe(mark.copyPuts);
  expect(f.server.trail.slice(mark.trail).filter((t) => t.startsWith("upload:") || t.startsWith(`put:${x}:`)), `no upload and no clear of the flag (${why})`).toEqual([]);
  expect(f.server.items.get(x)!.conflict, `the item's flag is as it was (${why})`).toBe(mark.flag);
}

const markNow = (f: ConflictFamily, seen: Seen, x: string) => ({ copyPuts: seen.copyPuts, trail: f.server.trail.length, flag: f.server.items.get(x)!.conflict });

/** The held records at rest (the copy's own holding area and the held store), each with the given-up versions it keeps. */
async function heldGivenUp(): Promise<{ vaultId: string; versions: { itemId: string; source: WireItem }[] }[]> {
  return (await heldCopiesAtRest(BOB)).map((r) => ({ vaultId: r.vault.vaultId, versions: (r as unknown as { givenUp?: { itemId: string; source: WireItem }[] }).givenUp ?? [] }));
}

/** Alice removes Bob from the vault and Bob's browser syncs: the vault leaves his account and is held. */
async function vaultLeaves(f: ConflictFamily, b: Browser): Promise<void> {
  await f.alice.store.removeVaultMember(f.vaultId, BOB);
  await settle(b, 2);
  expect(b.store.heldVaults().map((h) => h.vaultId), "rig: the vault is held").toEqual([f.vaultId]);
}

/** Alice adds Bob again and Bob accepts: the vault comes back to his account. */
async function vaultComesBack(f: ConflictFamily, b: Browser): Promise<void> {
  await f.alice.store.addVaultMember(f.vaultId, BOB, "writer");
  await b.store.sync().catch(() => undefined);
  const ask = b.shared.pendingAsks()[0];
  expect(ask, "rig: Bob is asked again").toBeDefined();
  expect((await b.shared.answer(ask!, true)).kind, "rig: Bob accepts the vault again").toBe("adopted");
  await settle(b, 2);
  expect(b.store.heldVaults(), "rig: the vault is back, held no more").toEqual([]);
}

describe("an owed copy given up keeps its version", () => {
  it("refused for good with no history of the version: the version stays held, nothing is sent again, no clear of the flag, and the line says it stays in this browser", async () => {
    const { f, x, seen } = await owedWithAFile(true);
    await settle(f.bob);
    expect(seen.copyPuts, "rig: the copy's put was refused").toBeGreaterThan(0);
    const said = givenUpSaid(f.bob);
    expect(said, "the give-up is said in the words of a version that stays").toEqual([fill(COPY_GIVEN_UP_OWED_ONE, BASE_DOC.name)]);
    expect(said.join(" "), "never that nothing is lost").not.toContain("Nothing is lost");
    expect(heldVersion(f.bob, x)?.notes, "the newer version stays held").toBe("third");
    expect(f.server.trail.slice(seen.trailAt).filter((t) => t.startsWith(`put:${x}:`)), "no clear of the flag was sent").toEqual([]);
    const mark = markNow(f, seen, x);
    await settle(f.bob, 3);
    await f.bob.store.sendOwedCopiesOnce();
    nothingSentSince(f, x, seen, mark, "later syncs and a removal's send-first");
    expect(heldVersion(f.bob, x)?.notes, "still held").toBe("third");
    expect(givenUpSaid(f.bob), "said once").toHaveLength(1);
  });

  it("with the offline copy, a reload: still held, still marked given up at rest, nothing sent, and counted at the next end where the copy stays", async () => {
    const { f, x, seen } = await owedWithAFile(true);
    await settle(f.bob);
    expect(await markStates(), "the mark at rest says given up").toEqual(["given-up"]);
    const mark = markNow(f, seen, x);
    const again = await reopenBob(f);
    await settle(again, 3);
    await again.store.sendOwedCopiesOnce();
    nothingSentSince(f, x, seen, mark, "a reload and its syncs");
    expect(heldVersion(again, x)?.notes, "the reloaded page holds it").toBe("third");
    expect(await markStates(), "still marked given up").toEqual(["given-up"]);
    const owed = await copiesOwedAtEnd(BOB, again.store);
    expect(owed.atRest, "never counted as a copy still waiting").toBe(0);
    expect(owed.givenUpAtRest, "counted apart, as given up").toBe(1);
    expect(keptChangesLine(0, owed), "an end where the copy stays says it stays").toBe(GIVEN_UP_STAY_ONE);
  });

  it("without the offline copy: the page-only line is said; a lock ends the page's hold, and nothing of the version is held after it", async () => {
    const { f, x, seen } = await owedWithAFile(false);
    await settle(f.bob);
    expect(givenUpSaid(f.bob), "the page-only line").toEqual([fill(COPY_GIVEN_UP_OWED_PAGE_ONE, BASE_DOC.name)]);
    expect(heldVersion(f.bob, x)?.notes, "held in the page").toBe("third");
    expect(await copiesGivenUpOnlyInPage(f.bob.store), "counted in the page").toBe(1);
    const mark = markNow(f, seen, x);
    await settle(f.bob, 2);
    nothingSentSince(f, x, seen, mark, "later syncs");
    // The lock: App moves the tab off the open vault, which closes its store; the next unlock opens a new page.
    f.bob.store.close();
    const next = await browser(f.server, f.bob.person, f.bob.contacts, { again: f.bob.profile, sync: false });
    expect(next.store.copySourceOf(x), "the next page holds nothing of it").toBeNull();
    expect(await copiesGivenUpOnlyInPage(next.store), "nor counts it").toBe(0);
    expect((await readWaiting(BOB)).kind, "nothing of it at rest").toBe("none");
    // The lock's own roads close the store and land on the unlock card with the lock's line alone.
    const app = readFileSync(fileURLToPath(new URL("../ui/App.tsx", import.meta.url)), "utf8");
    const body = (name: string): string => {
      const at = app.indexOf(`const ${name} = useCallback(`);
      expect(at, `rig: App.tsx declares ${name}`).toBeGreaterThan(0);
      return app.slice(at, app.indexOf("\n  }, [", at));
    };
    for (const name of ["lockPerTab", "lockLocal"]) {
      const road = body(name);
      for (const said of ["copiesOwedAtEnd", "owedCopiesLine", "givenUpLine", "landedElsewhereNotice", "keptChangesLine", "lostChangesLine", "clientEndLine"]) expect(road, `${name} adds no line (${said})`).not.toContain(said);
    }
    expect(body("lockPerTab"), "the per-tab lock lands with its own line").toContain('{ kind: "unlock", session: { ...meta, tokens: null }, notice }');
    expect(app, "leaving the open vault closes its store").toContain("return () => openStore.close();");
  });

  it("reader-only, and a version that does not open under the vault's key: each keeps the version and says the line with the item's name", async () => {
    for (const how of ["reader", "unreadable"] as const) {
      const { f, x, seen } = await owedWithAFile(true, true);
      await settle(f.bob);
      expect((await openVaultCache(BOB).then((c) => c.conflictCopyJobs())).length, `rig: the copy's job waits (${how})`).toBe(1);
      let b = f.bob;
      if (how === "reader") {
        await f.alice.store.setMemberRole(f.vaultId, BOB, "reader");
      } else {
        const cache = await openVaultCache(BOB);
        const [kept] = await cache.conflictCopyJobs();
        const job = JSON.parse(fromUtf8(f.bob.account.openLocalRecord("conflict-copy", kept!.sealed)!)) as { row: WireItem };
        job.row = { ...job.row, blob: toB64(randomBytes(200)) };
        await cache.putConflictCopyJob(kept!.copyId, f.bob.account.sealLocalRecord("conflict-copy", utf8(JSON.stringify(job))), kept!.owner);
        b = await reopenBob(f);
      }
      f.server.refuseUpload = null;
      await settle(b, 2);
      const notices = b.store.notices().filter((n) => n.kind === GIVEN_UP);
      expect(notices.map((n) => n.reason), `given up as ${how}`).toEqual([how]);
      expect(notices.map((n) => conflictCopyBody(n)), `the line with the item's name (${how})`).toEqual([fill(COPY_GIVEN_UP_OWED_ONE, BASE_DOC.name)]);
      expect(b.store.copySourceOf(x), `the version stays held (${how})`).not.toBeNull();
      expect(await markStates(), `marked given up (${how})`).toEqual(["given-up"]);
      const mark = markNow(f, seen, x);
      await settle(b, 2);
      const again = await reopenBob(f);
      await settle(again, 2);
      nothingSentSince(f, x, seen, mark, `${how}, then a reload`);
    }
  });

  it("a kept record of the copy that no longer opens: the version and its mark stay, marked given up, and the line is said with no name", async () => {
    const { f, x, seen } = await owedWithAFile(true, true);
    await settle(f.bob);
    const cache = await openVaultCache(BOB);
    const [kept] = await cache.conflictCopyJobs();
    expect(kept, "rig: the copy's job is kept at rest").toBeDefined();
    await cache.putConflictCopyJob(kept!.copyId, new Uint8Array(80).fill(7), kept!.owner);
    f.server.refuseUpload = null;
    const mark = markNow(f, seen, x);
    const b = await reopenBob(f);
    await settle(b, 2);
    expect(givenUpSaid(b), "the line with no name").toEqual([COPY_GIVEN_UP_OWED_UNKNOWN]);
    expect(heldVersion(b, x)?.notes, "the version stays held").toBe("third");
    expect(await markStates(), "marked given up").toEqual(["given-up"]);
    nothingSentSince(f, x, seen, mark, "the record that does not open");
    const again = await reopenBob(f);
    await settle(again, 2);
    nothingSentSince(f, x, seen, mark, "and a reload after it");
  });
});

describe("a given-up version of a vault that leaves the account goes with the vault into the holding area", () => {
  /**
   * Bob's browser after the copy was given up (refused for good) and then the vault left his account; [blob]: the newer
   * version as it was held before the vault left (no key of a vault that left opens it after).
   */
  async function givenUpThenHeld(): Promise<{ f: ConflictFamily; x: string; seen: Seen; blob: string }> {
    const r = await owedWithAFile(true);
    await settle(r.f.bob);
    expect(givenUpSaid(r.f.bob), "rig: given up").toHaveLength(1);
    expect(heldVersion(r.f.bob, r.x)?.notes, "rig: the newer version is held").toBe("third");
    const blob = r.f.bob.store.copySourceOf(r.x)!.blob;
    await vaultLeaves(r.f, r.f.bob);
    return { ...r, blob };
  }

  it("kept while the vault is held, with the vault and no longer as a live source; the hold keeps nothing unsaved for it", async () => {
    const { f, x, blob } = await givenUpThenHeld();
    const held = await heldGivenUp();
    expect(held.map((h) => [h.vaultId, h.versions.map((v) => v.itemId)]), "the held copy keeps the version").toEqual([[f.vaultId, [x]]]);
    expect(held[0]!.versions[0]!.source.blob, "the newer version itself").toBe(blob);
    expect(f.bob.store.copySourceOf(x), "no longer a live source").toBeNull();
    const h = f.bob.store.heldVaults()[0]!;
    expect(h.keepsUnsaved, "never counted as a change not saved elsewhere").toBe(false);
    expect((h as unknown as { givenUp?: number }).givenUp, "counted on the held copy").toBe(1);
    expect(await givenUpKeptWithHolds(BOB), "counted with the holds at rest").toBe(1);
  });

  it("the vault-gone give-up itself keeps the version with the held vault, and says the vault-gone line", async () => {
    const { f, x } = await owedWithAFile(true, true);
    await settle(f.bob);
    await vaultLeaves(f, f.bob);
    await settle(f.bob, 1);
    const notices = f.bob.store.notices().filter((n) => n.kind === GIVEN_UP);
    expect(notices.map((n) => n.reason), "given up as the vault is gone").toEqual(["gone"]);
    expect([COPY_GIVEN_UP_FLAGGED_GONE_UNKNOWN, fill(COPY_GIVEN_UP_FLAGGED_GONE_ONE, BASE_DOC.name)], "the vault-gone line as it was").toContain(conflictCopyBody(notices[0]!));
    expect((await heldGivenUp()).map((h) => h.versions.map((v) => v.itemId)), "kept with the held vault").toEqual([[x]]);
    expect(f.bob.store.copySourceOf(x), "no longer a live source").toBeNull();
  });

  it("back with the vault on an accepted invitation, still marked given up, and nothing sends it", async () => {
    const { f, x, seen } = await givenUpThenHeld();
    const mark = markNow(f, seen, x);
    await vaultComesBack(f, f.bob);
    expect(heldVersion(f.bob, x)?.notes, "the version is back as the source it was").toBe("third");
    expect(await markStates(), "still marked given up").toEqual(["given-up"]);
    await settle(f.bob, 2);
    const again = await reopenBob(f);
    await settle(again, 2);
    nothingSentSince(f, x, seen, mark, "back with the vault, and a reload");
  });

  for (const how of ["a sync after its day", "a reload after its day", "the person's own removal"] as const) {
    it(`gone when the hold drops the vault (${how}), and it never outlives it`, async () => {
      const { f, x } = await givenUpThenHeld();
      let b = f.bob;
      if (how === "the person's own removal") {
        await b.store.removeHeldCopy(f.vaultId);
      } else {
        const now = Date.now();
        vi.spyOn(Date, "now").mockReturnValue(now + HOLDING_MS + 60_000);
        if (how === "a sync after its day") await settle(b, 1);
        else b = await reopenBob(f);
      }
      expect(b.store.heldVaults(), `the hold dropped the vault (${how})`).toEqual([]);
      expect(await heldGivenUp(), `nothing of it held at rest (${how})`).toEqual([]);
      expect(await givenUpKeptWithHolds(BOB), `nor counted (${how})`).toBe(0);
      expect(b.store.copySourceOf(x), `no live source either (${how})`).toBeNull();
      expect([...((await owedCopyRowsAtRest(BOB))?.sources.keys() ?? [])], `no source at rest (${how})`).toEqual([]);
      vi.restoreAllMocks();
      vi.spyOn(console, "warn").mockImplementation(() => undefined);
      await vaultComesBack(f, b);
      expect(b.store.copySourceOf(x), `the vault coming back later brings nothing of it (${how})`).toBeNull();
    });
  }
});

describe("the removals of the offline copy that keep the held copies keep a given-up version held with them", () => {
  /** A given-up version held with the vault in the holding area of Bob's copy. */
  async function heldGivenUpVersion(): Promise<{ f: ConflictFamily; x: string }> {
    const r = await owedWithAFile(true);
    await settle(r.f.bob);
    await vaultLeaves(r.f, r.f.bob);
    expect((await heldGivenUp()).flatMap((h) => h.versions.map((v) => v.itemId)), "rig: the version is held with the vault").toEqual([r.x]);
    return r;
  }

  const removals: Record<string, (f: ConflictFamily) => Promise<unknown>> = {
    "an end the person did not ask for": () => wipeVaultCache(BOB, { keepHeld: true }),
    "the turn-off's and Settings' removal of the copy": () => wipeVaultCache(BOB, { keepHeld: true, ownTurnOff: true }),
    "a server's rule that forbids the copy": () => applyOrgOfflineCachePolicy(false, BOB),
    "the removal of a stopped copy": async () => {
      vi.stubGlobal("navigator", { locks: webLocks() });
      expect(await removeStoppedCopy(BOB), "rig: the stopped copy's removal ran").toBe("removed");
    },
  };
  for (const [name, remove] of Object.entries(removals)) {
    it(`${name}: the version stays with the held copy, and where an end counts it, it stays`, async () => {
      const { f, x } = await heldGivenUpVersion();
      const owed = await copiesOwedAtEnd(BOB, f.bob.store);
      expect(owed.givenUpAtRest ?? 0, "not among the versions the copy's removal takes").toBe(0);
      expect(owed.givenUpHeld, "counted with the held copies").toBe(1);
      const line = lostChangesLine("expired", undefined, 0, owed) ?? "";
      expect(line, "said to stay").toContain(GIVEN_UP_STAY_ONE);
      expect(line, "never said to go with the copy").not.toContain(GIVEN_UP_REMOVED_ONE);
      await remove(f);
      expect((await readWaiting(BOB)).kind, `rig: the copy went (${name})`).toBe("none");
      expect((await heldGivenUp()).flatMap((h) => h.versions.map((v) => v.itemId)), `kept with the held copy (${name})`).toEqual([x]);
    });
  }

  it("the person's sign-out asks about it as signing out removes it, and its wipe takes it", async () => {
    await heldGivenUpVersion();
    const ask = await signOutAsk(BOB);
    expect(ask?.text ?? "", "the sign-out's question counts it").toContain(GIVEN_UP_SIGN_OUT_ONE);
    await wipeVaultCache(BOB);
    expect(await heldGivenUp(), "gone with the sign-out").toEqual([]);
  });

  it("Forget this server asks about it as removed with this browser's copy, and its wipe takes it", async () => {
    await heldGivenUpVersion();
    const ask = await forgetServerAsk(BOB, async () => 0, { where: "no_backup" });
    expect(ask?.text ?? "", "the forgetting's question counts it").toContain(GIVEN_UP_REMOVED_ONE);
    await wipeVaultCache(BOB);
    expect(await heldGivenUp(), "gone with the forgetting").toEqual([]);
  });

  it("Remove from this device says it goes, right after its question, and takes it; the held copy's line never counts it as unsaved", async () => {
    const { f } = await heldGivenUpVersion();
    const h = f.bob.store.heldVaults()[0]!;
    expect(h.keepsUnsaved, "not kept for it past its day").toBe(false);
    expect(heldRemoveConfirm({ name: "Family", givenUp: (h as unknown as { givenUp?: number }).givenUp }), "the question, then the version it takes").toBe(`${fill(HELD_REMOVE_CONFIRM, "Family")} ${HELD_REMOVE_GIVEN_UP_ONE}`);
    expect(heldRemoveConfirm({ name: "Family" }), "control: none kept, the question alone").toBe(fill(HELD_REMOVE_CONFIRM, "Family"));
    expect(HELD_KEPT_UNSAVED, "rig: the unsaved line is a line of its own").not.toBe("");
    await f.bob.store.removeHeldCopy(f.vaultId);
    expect(await heldGivenUp(), "gone with the held copy").toEqual([]);
  });
});
