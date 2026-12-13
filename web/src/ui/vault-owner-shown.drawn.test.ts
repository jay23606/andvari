// The owner of each shared vault, drawn beside the vault wherever the web vault offers or lists it, so that a vault
// another person named to look like one of the person's own is told apart from it.
//
// PROVES: alice owns a shared "Family" (bob is a writer of it; the fake server lists no personal vault). Bob owns "F" + U+0430 + "mily"
//   (a Cyrillic a) and carol owns "Fam" + U+0131 + "ly" (a dotless i); alice writes to both. Alice's record calls bob
//   "Robert" + two no-break spaces + "Example"; carol was a contact when alice took her vault in and is not marked in
//   this browser any more. The server's member list calls bob "Family owner", carol "Carol owner" and alice "Alice
//   Example". In (1) the "+ Login" editor's vault picker, (2) an item's "Move to vault" targets and (3) the Sharing
//   screen's list of vaults: bob's vault carries alice's label for bob as the shown name makes it; carol's carries the
//   fixed words for someone who is not a contact and no name the server gives; alice's own vaults carry no one's name
//   (the "yours" words where the web draws them); and bob's look-alike and alice's "Family" read differently once their
//   names are set aside. The screen is the real vault screen over real VaultStores and the fake sync server
//   (fakesyncserver.testkit.ts), drawn as vaultscreen.testkit.ts draws it, with the member list served.
// RED TODAY: VaultInfo carries no owner (store.ts:119) and nothing draws one: the picker's and the move list's options
//   are vaultLabel(v) + " (shared)" (Vault.tsx:2821, :2283), "F\u0430mily (shared)" beside "Family (shared)", and the
//   Sharing row is the name, "shared vault" and the role (Sharing.tsx:217-220): no "Robert Example" anywhere.
// GREEN WITH: the owner of each shared vault from its verified log (memberRoster's owner row, its label only where the
//   owner's key is a current contact's here), drawn beside the vault in all three places, NOT_A_CONTACT where there is
//   no such contact, and the "yours" words or nothing for the person's own vaults.
import { act, createElement } from "react";
import { afterAll, beforeAll, describe, expect, it, onTestFinished } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import { ALICE, BOB, type Browser, browser, contact, FakeSyncServer, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import type { UsageWire } from "../vault/usage";
import { buttonNamed, click, closePage, draw, openPage, settle } from "./dom.testkit";
import { NOT_A_CONTACT, shownName, YOURS } from "./sharedVaultOwnerSeam";
import { Vault } from "./Vault";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const CAROL = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const LABEL = "Robert\u00A0\u00A0Example";
const LOOKALIKE = "F\u0430mily";
const STRANGERS = "Fam\u0131ly";
const SERVER_NAMES = new Map([[BOB, "Family owner"], [CAROL, "Carol owner"], [ALICE, "Alice Example"]]);

/** How a text reads: without what draws nothing, white space as one space. */
const reads = (s: string) => s.replace(/[\p{Cc}\p{Cf}\u2028\u2029]/gu, "").replace(/\s+/gu, " ").trim();
const shown = (s: string) => [...s].map((c) => { const cp = c.codePointAt(0)!; return cp >= 0x20 && cp < 0x7f ? c : `<${cp.toString(16)}>`; }).join("");

/** The vault screen over [who]'s store, as vaultscreen.testkit.ts draws it, whose client also serves the member list. */
async function drawn(who: Browser) {
  const page = openPage();
  page.history.replaceState(null, "", "/");
  const client = {
    events: () => () => {},
    hibpRange: async () => "",
    vaultMembers: async () => [...SERVER_NAMES].map(([userId, displayName]) => ({ userId, email: `${userId.slice(0, 4)}@example.com`, displayName, role: "writer", identityPub: "", addedAt: 0 })),
  } as unknown as ApiClient;
  const usageWire: UsageWire = { usage: async () => ({ sealedUsage: null }), putUsage: async () => ({}) };
  const d = await draw(
    createElement(Vault, {
      account: who.account,
      store: who.store,
      client,
      usageWire,
      email: "alice@example.com",
      policy: null,
      isAdmin: false,
      mustChangePassword: false,
      offlineRecoveryReminder: false,
      onLock: () => {},
      onRevoked: () => {},
    }),
  );
  await settle();
  let mounted = true;
  onTestFinished(async () => {
    if (mounted) await d.unmount();
  });
  return { page: d.page, unmount: async () => { mounted = false; await act(async () => d.unmount()); } };
}

interface World {
  alice: Browser;
  ids: { own: string; theirs: string; stranger: string };
}

async function world(): Promise<World> {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const c = person(CAROL);
  const alice = await browser(server, a, [contact(b, LABEL), contact(c, "Carol")]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const carol = await browser(server, c, [contact(a, "Alice")]);
  const theirs = await bob.store.createSharedVault(LOOKALIKE);
  await bob.store.addVaultMember(theirs, ALICE, "writer");
  const stranger = await carol.store.createSharedVault(STRANGERS);
  await carol.store.addVaultMember(stranger, ALICE, "writer");
  await alice.store.sync();
  for (let guard = 0; alice.shared.pendingAsks().length > 0 && guard < 10; guard++) {
    expect((await alice.shared.answer(alice.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await alice.store.sync();
  }
  const own = await alice.store.createSharedVault("Family");
  await alice.store.addVaultMember(own, BOB, "writer");
  await alice.store.save(null, { type: "login", name: "Bank", login: { username: "u", password: "pw" } }, [], undefined, own);
  // Carol is no longer marked as current in this browser (her record stays in the account's state).
  alice.shared.currency.drop(CAROL);
  await alice.store.sync();
  for (const id of [own, theirs, stranger]) expect(listed(alice.store, id), id).toBe(true);
  // The rig: alice's browser holds bob as a current contact under her label, carol as a contact that is not current here.
  expect(alice.shared.contacts.current(BOB)?.labelText).toBe(LABEL);
  expect(alice.shared.contacts.current(CAROL)).toBeNull();
  expect(alice.shared.contacts.list().some((e) => e.record.userId === CAROL)).toBe(true);
  return { alice, ids: { own, theirs, stranger } };
}

/** The checks every place makes over [texts], the text drawn for each vault id. */
function checked(where: string, texts: ReadonlyMap<string, string>, w: World, mine: readonly string[]) {
  const t = (id: string) => texts.get(id) ?? "";
  expect([w.ids.theirs, w.ids.stranger, ...mine].filter((id) => !texts.has(id)), `the rig, ${where}: every vault is drawn`).toEqual([]);
  expect(t(w.ids.theirs).includes(LOOKALIKE) && t(w.ids.stranger).includes(STRANGERS) && mine.every((id) => id !== w.ids.own || t(id).includes("Family")), `the rig, ${where}: by name`).toBe(true);
  const label = shownName(LABEL);
  const names = [...SERVER_NAMES.values(), label];
  const own = mine.map(t);
  const found = {
    "bob's vault carries alice's label for bob": t(w.ids.theirs).includes(label),
    "carol's vault carries the words for someone who is not a contact": t(w.ids.stranger).includes(NOT_A_CONTACT),
    "carol's vault carries no name the server gives": [...SERVER_NAMES.values()].every((n) => !t(w.ids.stranger).includes(n)),
    "alice's own vaults carry no one's name": own.every((x) => names.every((n) => !x.includes(n)) && !x.includes(NOT_A_CONTACT)),
    "alice's own vaults carry the words for her own": own.every((x) => YOURS === null || x.includes(YOURS)),
    "bob's look-alike and alice's Family read differently": !mine.includes(w.ids.own) || reads(t(w.ids.own).replace("Family", "")) !== reads(t(w.ids.theirs).replace(LOOKALIKE, "")),
  };
  expect(found, `${where}: ${[...texts.values()].map(shown).join(" || ")}`).toEqual(Object.fromEntries(Object.keys(found).map((k) => [k, true])));
}

/** The option texts of [select] by vault id. */
const optionTexts = (select: HTMLSelectElement | null): Map<string, string> => new Map([...(select?.options ?? [])].map((o) => [o.value, o.textContent ?? ""] as const));

describe("the owner of each shared vault, beside it wherever the web vault offers or lists it", () => {
  it("the new item's vault picker", async () => {
    const w = await world();
    const screen = await drawn(w.alice);
    await click(buttonNamed(screen.page, "+ Login"));
    const texts = optionTexts(screen.page.querySelector("form.sheet select") as HTMLSelectElement | null);
    checked("new item", texts, w, [w.ids.own]);
  });

  it("an item's move targets", async () => {
    const w = await world();
    const screen = await drawn(w.alice);
    const row = [...screen.page.querySelectorAll("button.item")].find((r) => (r.querySelector(".name")?.textContent ?? "") === "Bank");
    expect(row, "the rig: the item is listed").toBeDefined();
    await click(row!);
    await click(buttonNamed(screen.page, "Move to vault\u2026"));
    const texts = optionTexts(screen.page.querySelector('select[aria-label="Move to another vault"]') as HTMLSelectElement | null);
    checked("move", texts, w, []);
  });

  it("the Sharing screen's list of vaults", async () => {
    const w = await world();
    const screen = await drawn(w.alice);
    await click(buttonNamed(screen.page, "Sharing"));
    await settle();
    const rows = [...screen.page.querySelectorAll(".list .item.static")].map((r) => r.textContent ?? "");
    const byName = (name: string) => rows.filter((r) => r.includes(name));
    const one = (found: string[], what: string) => {
      expect(found.length, `the rig: one row for ${what}: ${rows.map(shown).join(" || ")}`).toBe(1);
      return found[0]!;
    };
    const texts = new Map([
      [w.ids.own, one(byName("Family"), "Family")],
      [w.ids.theirs, one(byName(LOOKALIKE), "the look-alike")],
      [w.ids.stranger, one(byName(STRANGERS), "carol's vault")],
    ]);
    checked("Sharing", texts, w, [w.ids.own]);
  });
});

// PROVES: bob owns, beside alice's own "Family", vaults named to read as hers in other ways: "F" + U+0430 + "mily"
//   (which a same-name rule may number "Family (1 of 2 with this name)"), one named literally "Family (1 of 2 with this
//   name)", one "Family" + U+2800 (a braille blank, which draws nothing) and one "Fam" + U+16FE4 + "ily" (a filler that
//   draws nothing). In the "+ Login" picker and the Sharing list: (a) the literal one carries alice's label for bob, and
//   alice's "Family" and it never read alike, whatever form a same-name rule gives either; (b) the U+2800 and U+16FE4
//   ones carry alice's label for bob, and alice's "Family" carries no one's name.
// RED TODAY: no option or row carries an owner (Vault.tsx:2821, Sharing.tsx:217-220): bob's vaults are drawn by their
//   names alone ("Family (1 of 2 with this name) (shared)", "Family\u2800 (shared)", ...), with no "Robert Example".
// GREEN WITH: the owner beside every shared vault that is not the person's own, as above.
const LITERAL = "Family (1 of 2 with this name)";
const BRAILLE = "Family\u2800";
const FILLER = "Fam\uD81B\uDFE4ily";

async function namesWorld() {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, LABEL)]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const ids: Record<string, string> = {};
  for (const name of [LOOKALIKE, LITERAL, BRAILLE, FILLER]) {
    ids[name] = await bob.store.createSharedVault(name);
    await bob.store.addVaultMember(ids[name]!, ALICE, "writer");
  }
  await alice.store.sync();
  for (let guard = 0; alice.shared.pendingAsks().length > 0 && guard < 10; guard++) {
    expect((await alice.shared.answer(alice.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
    await alice.store.sync();
  }
  ids.own = await alice.store.createSharedVault("Family");
  await alice.store.sync();
  for (const id of Object.values(ids)) expect(listed(alice.store, id), id).toBe(true);
  // The rig: alice's store holds bob's names as he wrote them.
  for (const name of [LOOKALIKE, LITERAL, BRAILLE, FILLER]) expect(alice.store.vaults().find((v) => v.vaultId === ids[name])?.name).toBe(name);
  return { alice, ids };
}

/** The text drawn for each of alice's vaults: in the "+ Login" picker, or in the Sharing list (rows matched by name). */
async function namesDrawn(where: "picker" | "sharing"): Promise<{ own: string; byName: Map<string, string> }> {
  const { alice, ids } = await namesWorld();
  const screen = await drawn(alice);
  if (where === "picker") {
    await click(buttonNamed(screen.page, "+ Login"));
    const texts = optionTexts(screen.page.querySelector("form.sheet select") as HTMLSelectElement | null);
    const missing = Object.values(ids).filter((id) => !texts.has(id));
    expect(missing, "the rig: every vault is offered").toEqual([]);
    return { own: texts.get(ids.own!)!, byName: new Map([LOOKALIKE, LITERAL, BRAILLE, FILLER].map((n) => [n, texts.get(ids[n]!)!])) };
  }
  await click(buttonNamed(screen.page, "Sharing"));
  await settle();
  const rows = [...screen.page.querySelectorAll(".list .item.static")];
  const nameOf = (r: Element) => r.querySelector(".name")?.textContent ?? "";
  const one = (name: string) => {
    const found = rows.filter((r) => nameOf(r) === name);
    expect(found.length, `the rig: one row named ${shown(name)}: ${rows.map((r) => shown(r.textContent ?? "")).join(" || ")}`).toBe(1);
    return found[0]!.textContent ?? "";
  };
  return { own: one("Family"), byName: new Map([LOOKALIKE, LITERAL, BRAILLE, FILLER].map((n) => [n, one(n)])) };
}

for (const where of ["picker", "sharing"] as const) {
  describe(`vaults named to read as the person's own, in the ${where === "picker" ? "new item's vault picker" : "Sharing list"}`, () => {
    it("a vault named like a same-name form of the person's own carries its owner, and the two never read alike", async () => {
      const d = await namesDrawn(where);
      const label = shownName(LABEL);
      const literal = d.byName.get(LITERAL)!;
      const found = {
        "the literal one carries alice's label for bob": literal.includes(label),
        "alice's Family carries no one's name": !d.own.includes(label) && !d.own.includes(NOT_A_CONTACT),
        "the two never read alike": reads(d.own) !== reads(literal),
      };
      expect(found, `${shown(d.own)} || ${shown(literal)}`).toEqual(Object.fromEntries(Object.keys(found).map((k) => [k, true])));
    });

    it("vaults whose names hide a braille blank or a filler carry their owner; the person's own carries no name", async () => {
      const d = await namesDrawn(where);
      const label = shownName(LABEL);
      const found = {
        "Family + U+2800 carries alice's label for bob": d.byName.get(BRAILLE)!.includes(label),
        "Fam + U+16FE4 + ily carries alice's label for bob": d.byName.get(FILLER)!.includes(label),
        "the look-alike carries alice's label for bob": d.byName.get(LOOKALIKE)!.includes(label),
        "alice's Family carries no one's name": !d.own.includes(label) && !d.own.includes(NOT_A_CONTACT),
      };
      expect(found, [d.own, ...d.byName.values()].map(shown).join(" || ")).toEqual(Object.fromEntries(Object.keys(found).map((k) => [k, true])));
    });
  });
}
