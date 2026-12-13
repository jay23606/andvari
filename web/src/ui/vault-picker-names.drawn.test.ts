// The new item's vault picker, drawn over real stores, when another owner names a shared vault to look like one of the
// person's own: the person can tell the two apart and sees which vaults are shared before any name.
//
// PROVES: bob owns a shared vault "Family". Alice owns three shared vaults bob writes to, renamed "Family" + U+200B,
//   "Family" + 300 no-break spaces, and U+202E + "ylimaF" (which a browser draws as "Family"). In the new login's vault
//   picker: (1) the option of bob's "Family" and of alice's "Family" + U+200B read differently, each with its own made
//   date; (2) no option's text carries a format or control character, a line or paragraph separator, or a no-break
//   space; (3) every shared vault's option begins with the shared marker, before any name, so that padding or a
//   direction override cannot push the marker out of view; (4) the padded name and (5) the overridden name in
//   particular. The page is the real vault screen (vaultscreen.testkit.ts) over real VaultStores and the fake sync
//   server; the server serves each vault's made time (the fake serves 0).
// RED TODAY: Vault.tsx:2819-2823 writes vaultLabel(v) + " (shared)": the two options are "Family (shared)" and
//   "Family\u200B (shared)", which read alike and carry no dates (the same-name check compares the names as written);
//   the U+200B, the 300 U+00A0 and the U+202E reach the option's text; and the marker comes after the name.
// GREEN WITH: the same-name check on the cleaned, NFKC-folded name; the shown name (core's label in TypeScript) in every
//   option; the shared marker (SHARED_MARKER in shownNamesSeam.ts) first in a shared vault's option.
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, browser, contact, FakeSyncServer, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { buttonNamed, click, closePage } from "./dom.testkit";
import { SHARED_MARKER } from "./shownNamesSeam";
import { madeWhen } from "./vaultlabel";
import { drawVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const UNSEEN = /[\p{Cc}\p{Cf}\u2028\u2029\u00A0]/u;
/** How a text reads: without what draws nothing, white space as one space. */
const reads = (s: string) => s.replace(/[\p{Cc}\p{Cf}\u2028\u2029]/gu, "").replace(/\s+/gu, " ").trim();
/** Code points written out, for a failure message. */
const shown = (s: string) => [...s].map((c) => { const cp = c.codePointAt(0)!; return cp >= 0x20 && cp < 0x7f ? c : `<${cp.toString(16)}>`; }).join("");

const LOOKALIKE = "Family\u200B";
const PADDED = "Family" + "\u00A0".repeat(300);
const OVERRIDE = "\u202EylimaF";

/** Each vault's made time, as the server serves it. */
const MADE = [Date.UTC(2026, 10, 16, 21, 31), Date.UTC(2026, 10, 18, 9, 5), Date.UTC(2026, 10, 20, 14, 47), Date.UTC(2026, 10, 22, 7, 12)] as const;

interface Picker {
  ids: { own: string; lookalike: string; padded: string; override: string };
  made: Map<string, number>;
  /** The picker's option text for each vault id. */
  text: Map<string, string>;
}

/** Bob's own shared "Family" and alice's three shared vaults bob writes to, renamed; bob opens a new login's editor. */
async function picker(): Promise<Picker> {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const own = await bob.store.createSharedVault("Family");
  const theirs: string[] = [];
  for (const start of ["Garden one", "Garden two", "Garden three"]) {
    const id = await alice.store.createSharedVault(start);
    await alice.store.addVaultMember(id, BOB, "writer");
    theirs.push(id);
  }
  await bob.store.sync();
  for (let guard = 0; bob.shared.pendingAsks().length > 0 && guard < 10; guard++) {
    expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await bob.store.sync();
  }
  const [lookalike, padded, override] = theirs as [string, string, string];
  await alice.store.renameVault(lookalike, LOOKALIKE);
  await alice.store.renameVault(padded, PADDED);
  await alice.store.renameVault(override, OVERRIDE);
  const made = new Map([own, lookalike, padded, override].map((id, i) => [id, MADE[i]!] as const));
  server.tamper = (r) => ({ ...r, vaults: r.vaults.map((v) => (made.has(v.vaultId) ? { ...v, createdAt: made.get(v.vaultId)! } : v)) });
  await bob.store.sync();
  for (const id of made.keys()) expect(listed(bob.store, id), id).toBe(true);
  // The rig: bob's store holds alice's names as she wrote them, and the made times served.
  expect(new Map(bob.store.vaults().map((v) => [v.vaultId, [v.name, v.createdAt]]))).toEqual(
    new Map([[own, ["Family", MADE[0]]], [lookalike, [LOOKALIKE, MADE[1]]], [padded, [PADDED, MADE[2]]], [override, [OVERRIDE, MADE[3]]]]),
  );

  const screen = await drawVault(bob);
  await click(buttonNamed(screen.page, "+ Login"));
  const select = screen.page.querySelector("form.sheet select") as HTMLSelectElement | null;
  expect(select, screen.text()).not.toBeNull();
  const text = new Map([...select!.options].filter((o) => made.has(o.value)).map((o) => [o.value, o.textContent ?? ""] as const));
  expect([...text.keys()].sort(), "every vault bob may write to is offered").toEqual([...made.keys()].sort());
  return { ids: { own, lookalike, padded, override }, made, text };
}

describe("the new item's vault picker with another owner's look-alike vault", () => {
  it("bob's \"Family\" and alice's \"Family\" + U+200B read differently, each with its own made date", async () => {
    const p = await picker();
    const own = p.text.get(p.ids.own)!;
    const theirs = p.text.get(p.ids.lookalike)!;
    expect({
      readAlike: reads(own) === reads(theirs),
      ownDate: own.includes(madeWhen(p.made.get(p.ids.own))),
      theirDate: theirs.includes(madeWhen(p.made.get(p.ids.lookalike))),
    }, `${shown(own)} | ${shown(theirs)}`).toEqual({ readAlike: false, ownDate: true, theirDate: true });
  });

  it("no option carries a format or control character, a separator or a no-break space", async () => {
    const p = await picker();
    const carrying = [...p.text.values()].filter((t) => UNSEEN.test(t)).map((t) => shown(t).slice(0, 120));
    expect(carrying).toEqual([]);
  });

  it("every shared vault's option begins with the shared marker, before any name", async () => {
    const p = await picker();
    const notFirst = [...p.text.values()].filter((t) => !t.trimStart().startsWith(SHARED_MARKER)).map((t) => shown(t).slice(0, 120));
    expect(notFirst).toEqual([]);
  });

  it("a name padded with 300 no-break spaces still shows the marker first", async () => {
    const p = await picker();
    const t = p.text.get(p.ids.padded)!;
    expect(t.trimStart().startsWith(SHARED_MARKER), shown(t).slice(0, 120)).toBe(true);
  });

  it("a name carrying U+202E still shows the marker first", async () => {
    const p = await picker();
    const t = p.text.get(p.ids.override)!;
    expect(t.trimStart().startsWith(SHARED_MARKER), shown(t)).toBe(true);
  });
});
