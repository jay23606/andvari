// The add-member picker of a shared vault, drawn: a contact to connect with again, or one that uses something this
// version cannot check yet, is shown as its name and the picker's own approved line, with no chip, and is never a
// choice. No act on the picker (a click on any part of such a row, Enter or Space on it, the role choice, Add) adds
// such a contact; a current contact is picked and added as before. The add's own refusal of a contact that is not current here is pinned at the log
// (grant.share.standing.test.ts, linkagain.shares.test.ts): this file pins the picker.
import { createElement } from "react";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import type { SharedLogSession } from "../vault/sharedlogs";
import type { VaultStore } from "../vault/store";
import { LOG_ADD_NONE, LOG_NEEDS_NEWER_CONTACT, PICK_LINK_AGAIN } from "./copy";
import { buttonNamed, click, closePage, draw, type Drawn, openPage, settle } from "./dom.testkit";
import { LogAddMember } from "./LogAddMember";

const V = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
const BOB = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
const LENA = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
const NILS = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee";
const DAVE = "ffffffff-ffff-4fff-8fff-ffffffffffff";

type Standing = "current" | "not_current" | "link_again" | "needs_newer";

/** A session whose contact book lists [contacts] with their standing on this browser, and a vault with no members. */
function sessionWith(contacts: { userId: string; label: string; use: Standing }[]): SharedLogSession {
  return {
    contacts: {
      list: () =>
        contacts.map((c) => ({
          record: { userId: c.userId, identityPub: "k", label: "", method: "link", verifiedAt: 1, compared: true, madeOn: V, extra: new Map() },
          current: c.use === "current" ? "confirmed" : null,
          use: c.use,
          labelText: c.label,
        })),
    },
    logs: { verifiedState: () => ({ members: {} }) },
  } as unknown as SharedLogSession;
}

const BOOK = [
  { userId: BOB, label: "Bob", use: "current" as const },
  { userId: LENA, label: "Lena", use: "link_again" as const },
  { userId: NILS, label: "Nils", use: "needs_newer" as const },
  { userId: DAVE, label: "Dave", use: "not_current" as const },
];

/** The store's add, recorded: every (vault, contact, role) the picker asked it to add. */
function recordingStore(): { store: VaultStore; added: string[] } {
  const added: string[] = [];
  const store = { addVaultMember: async (vaultId: string, userId: string, role: string) => void added.push(`${vaultId} ${userId} ${role}`) };
  return { store: store as unknown as VaultStore, added };
}

let drawn: Drawn | null = null;
async function drawPicker(shared: SharedLogSession, store: VaultStore): Promise<HTMLElement> {
  drawn = await draw(createElement(LogAddMember, { vaultId: V, store, shared, onAdded: async () => {}, onHeld: () => {} }));
  return drawn.page;
}

/** The row of the contact named [name]: a choice (a label row) or a line the picker cannot add (a member line). */
function rowOf(page: HTMLElement, name: string): HTMLElement {
  const shown = [...page.querySelectorAll(".attach-name, .member-line-name")].find((e) => e.textContent === name);
  if (!shown) throw new Error(`test: no row shows ${name}`);
  return shown.closest(".attach-row, .member-line") as HTMLElement;
}

async function key(el: HTMLElement, k: string): Promise<void> {
  const { act } = await import("react");
  await act(async () => {
    el.dispatchEvent(new window.KeyboardEvent("keydown", { key: k, bubbles: true, cancelable: true }) as unknown as Event);
    el.dispatchEvent(new window.KeyboardEvent("keyup", { key: k, bubbles: true, cancelable: true }) as unknown as Event);
  });
  await settle();
}

beforeEach(() => {
  openPage();
});

afterEach(async () => {
  await drawn?.unmount();
  drawn = null;
  await closePage();
});

describe("the add-member picker and the contacts it cannot add", () => {
  it("a contact to connect with again and one that needs a newer version are shown with why, as rows that hold no control; one not current here stays out", async () => {
    const { store } = recordingStore();
    const page = await drawPicker(sessionWith(BOOK), store);
    const lena = rowOf(page, "Lena");
    const nils = rowOf(page, "Nils");
    expect(lena.textContent, "the name, then the picker's own line, and nothing else").toBe(`Lena${PICK_LINK_AGAIN}`);
    expect(nils.textContent, "the name, then the picker's own line, and nothing else").toBe(`Nils${LOG_NEEDS_NEWER_CONTACT}`);
    expect(lena.querySelector(".member-line-note")?.textContent, "the line takes its own line under the name").toBe(PICK_LINK_AGAIN);
    expect(nils.querySelector(".member-line-note")?.textContent, "the line takes its own line under the name").toBe(LOG_NEEDS_NEWER_CONTACT);
    expect(page.textContent).not.toContain("Dave");
    for (const row of [lena, nils]) {
      expect(row.querySelector(".tag"), "no chip: the line says why").toBeNull();
      expect(row.tagName, "not a label: a click on it picks nothing").not.toBe("LABEL");
      expect(row.querySelectorAll("input, button, select, textarea, label, a, [tabindex], [role=radio]").length, "no control in the row").toBe(0);
      expect(row.closest("[role=radiogroup]"), "outside the choices").toBeNull();
    }
    // Control: one radio, for the one current contact.
    const radios = [...page.querySelectorAll("input[type=radio]")] as HTMLInputElement[];
    expect(radios.length).toBe(1);
    expect(rowOf(page, "Bob").contains(radios[0]!)).toBe(true);
  });

  it("no act on the picker adds such a contact, while a current contact is picked and added (the control)", async () => {
    const { store, added } = recordingStore();
    const page = await drawPicker(sessionWith(BOOK), store);
    const add = buttonNamed(page, "Add");
    for (const name of ["Lena", "Nils"]) {
      const row = rowOf(page, name);
      for (const part of [row, ...row.querySelectorAll("*")] as HTMLElement[]) {
        await click(part);
        await key(part, "Enter");
        await key(part, " ");
      }
      expect(add.disabled, `${name}: nothing is picked, so Add stays off`).toBe(true);
      await click(add);
    }
    const role = page.querySelector("select") as HTMLSelectElement;
    const { act } = await import("react");
    await act(async () => {
      role.value = "reader";
      role.dispatchEvent(new window.Event("change", { bubbles: true }) as unknown as Event);
    });
    await settle();
    await click(add);
    expect(added, "nothing was added by the acts above").toEqual([]);

    // Control: the current contact is picked and added, with the role chosen.
    const radio = page.querySelector("input[type=radio]") as HTMLInputElement;
    await click(radio);
    expect(add.disabled).toBe(false);
    await click(add);
    expect(added).toEqual([`${V} ${BOB} reader`]);
  });

  it("where every contact is one the picker cannot add, it says nobody can be added and still shows them with why", async () => {
    const { store, added } = recordingStore();
    const page = await drawPicker(sessionWith(BOOK.filter((c) => c.use !== "current")), store);
    expect(page.textContent).toContain(LOG_ADD_NONE);
    expect(rowOf(page, "Lena").textContent).toBe(`Lena${PICK_LINK_AGAIN}`);
    expect(rowOf(page, "Nils").textContent).toBe(`Nils${LOG_NEEDS_NEWER_CONTACT}`);
    expect(page.querySelectorAll("input, button, select").length, "no choice, no role, no Add").toBe(0);
    expect(added).toEqual([]);
  });
});
