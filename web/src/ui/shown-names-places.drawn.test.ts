// Names another person chose, drawn in the vault screen's list and in a vault's member list: one safe line each, as
// core's label makes it.
//
// PROVES: (1) the item row's name (Vault.tsx renderRow, the ".name" line) is core ItemText.label's line of the item's
//   name: a name with overrides, isolates, a zero-width space, a NUL, a line feed and a line separator shows as
//   "Bankmoc.evil second line x", and a 300-letter name as 200 letters and an ellipsis; (2) the vault tag on a shared
//   item's row (".tag.vault-name") carries no format or control character; (3) a member's name in the member panel
//   (Sharing.tsx MemberPanel, memberName) carries none either: a contact's label and the name the server gives an
//   unverified member are both shown as their labels. The list is the real vault screen over real VaultStores
//   (vaultscreen.testkit.ts); the member panel is drawn over a stand-in store, as member-panel.drawn.test.ts draws it.
// RED TODAY: Vault.tsx draws `it.doc.name` and `vaultNameById.get(it.vaultId)` as written, and memberName hands back the
//   label or the server's name as written: the row shows "Bank\u202Emoc.evil\u202C\u0000\nsecond line..." and all 300
//   letters, the tag shows "Fam\u200Bily\u202E", and the member names keep their U+202E, U+2069, U+2067 and U+0085.
// GREEN WITH: the shown name (core's label in TypeScript) for the item row, the vault tag and every member name.
import { createElement } from "react";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import type { ApiClient } from "../api/client";
import { initSodium } from "../crypto/sodium";
import type { RosterRow, SharedLogSession } from "../vault/sharedlogs";
import type { VaultStore } from "../vault/store";
import { ALICE, BOB, browser, contact, FakeSyncServer, freshDb, listed, person } from "../vault/fakesyncserver.testkit";
import { ROSTER_UNVERIFIED } from "./copy";
import { closePage, draw, openPage, settle } from "./dom.testkit";
import { MemberPanel } from "./Sharing";
import { drawVault } from "./vaultscreen.testkit";

beforeAll(async () => {
  await initSodium();
});
afterAll(async () => {
  await closePage();
});

const UNSEEN = /[\p{Cc}\p{Cf}\u2028\u2029]/u;
const shown = (s: string) => [...s].map((c) => { const cp = c.codePointAt(0)!; return cp >= 0x20 && cp < 0x7f ? c : `<${cp.toString(16)}>`; }).join("");

/** The item names alice writes, and core's label of each (ItemText.kt:26-32, :47-55; core's content test, see shown-name.label.test.ts, :33/:38). */
const TURNED = "Bank\u202Emoc.evil\u202C\u0000\nsecond line\u2028\u200B\u2066x\u2069";
const TURNED_SHOWN = "Bankmoc.evil second line x";
const LONG = "N".repeat(300);
const LONG_SHOWN = "N".repeat(200) + "\u2026";
const VAULT = "Fam\u200Bily\u202E";

/** Alice owns the shared vault [VAULT] with the two items; bob, a writer of it, has the vault screen open. */
async function listDrawn() {
  freshDb();
  const server = new FakeSyncServer();
  const a = person(ALICE);
  const b = person(BOB);
  const alice = await browser(server, a, [contact(b, "Bob")]);
  const bob = await browser(server, b, [contact(a, "Alice")]);
  const vault = await alice.store.createSharedVault("Garden");
  await alice.store.addVaultMember(vault, BOB, "writer");
  await alice.store.renameVault(vault, VAULT);
  for (const name of [TURNED, LONG]) await alice.store.save(null, { type: "login", name, login: { username: "u", password: "pw" } }, [], undefined, vault);
  await bob.store.sync();
  expect((await bob.shared.answer(bob.shared.pendingAsks()[0]!, true)).kind).toBe("adopted");
  await bob.store.sync();
  expect(listed(bob.store, vault)).toBe(true);
  // The rig: bob's store holds the names as alice wrote them.
  expect(bob.store.vaults().find((v) => v.vaultId === vault)?.name).toBe(VAULT);
  expect(bob.store.list().filter((i) => i.vaultId === vault).map((i) => i.doc.name).sort()).toEqual([TURNED, LONG].sort());
  const screen = await drawVault(bob);
  const rows = [...screen.page.querySelectorAll("button.item")];
  expect(rows.length, screen.text()).toBe(2);
  const row = (starts: string) => rows.find((r) => (r.querySelector(".name")?.textContent ?? "").startsWith(starts))!;
  return { screen, turned: row("Bank"), long: row("NNN") };
}

describe("the vault screen's list draws each name as core's label", () => {
  it("an item row's name is one safe line, cut at 200", async () => {
    const { turned, long } = await listDrawn();
    expect({ turned: shown(turned.querySelector(".name")!.textContent ?? ""), long: long.querySelector(".name")!.textContent }).toEqual({ turned: TURNED_SHOWN, long: LONG_SHOWN });
  });

  it("a shared item's vault tag carries no format or control character", async () => {
    const { turned, long } = await listDrawn();
    const tags = [turned, long].map((r) => r.querySelector(".tag.vault-name")?.textContent ?? "(no tag)");
    expect(tags.filter((t) => UNSEEN.test(t) || !t.includes("Family")).map(shown)).toEqual([]);
  });
});

const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const ME = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
const B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const C = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";

/** A contact's label and an unverified member's server name, and core's label of each (ItemText.kt:26-32). */
const LABEL = "Bob\u202Elive\u2069\u0000\nX";
const LABEL_SHOWN = "Boblive X";
const SERVER_NAME = "Carol\u2067\u0085x";
const SERVER_NAME_SHOWN = "Carol x";

/** The store as the member panel reads it: the owner (this person), a contact who is a writer, an unverified reader. */
function rosterStore(): VaultStore {
  const rows: RosterRow[] = [
    { userId: ME, role: "owner", label: null, self: true },
    { userId: B, role: "writer", label: LABEL, self: false },
    { userId: C, role: "reader", label: null, self: false },
  ];
  const shared = {
    contacts: { list: () => [] },
    logs: { verifiedState: () => ({ members: {} }), refusedOffer: () => null, dismissRefusedOffer: () => {} },
  } as unknown as SharedLogSession;
  const known = {
    memberRoster: () => ({ rows, mayBeIncomplete: false, stale: false }),
    sharedLogs: () => shared,
    pendingTransferFor: () => null,
    moveDeleteWaiting: () => false,
    movePlan: () => null,
    heldChangeFor: () => null,
    list: () => [],
  };
  // Every other question the panel's parts ask of the store has no answer here.
  return new Proxy(known, { get: (t, k) => (k in t ? t[k as keyof typeof t] : () => null) }) as unknown as VaultStore;
}

describe("a vault's member list draws each member's name as core's label", () => {
  it("a contact's label and an unverified member's server name carry no format or control character", async () => {
    openPage();
    const client = { vaultMembers: async () => [{ userId: C, displayName: SERVER_NAME }] } as unknown as ApiClient;
    const drawn = await draw(
      createElement(MemberPanel, {
        vault: { vaultId: V, type: "shared", name: "Family", role: "owner" },
        store: rosterStore(),
        client,
        onChanged: () => {},
        onBackup: () => {},
        copying: null,
        setCopying: () => {},
        copiedNote: "",
        setCopiedNote: () => {},
        onDeletedNote: () => {},
        onMovedNote: () => {},
      }),
    );
    try {
      await settle();
      const names = [...drawn.page.querySelectorAll(".attach-name")].map((e) => e.textContent ?? "");
      // The rig: the server's name for the unverified member arrived.
      expect(names.some((n) => n.includes(ROSTER_UNVERIFIED) && n.includes("Carol")), names.map(shown).join(" | ")).toBe(true);
      expect(names.map(shown)).toEqual(["You", LABEL_SHOWN, `${SERVER_NAME_SHOWN} \u2014 ${ROSTER_UNVERIFIED}`].map(shown));
    } finally {
      await drawn.unmount();
    }
  });
});
