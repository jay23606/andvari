// The label of a vault whose name reads like another vault's never reads like that other vault's label: where the made
// times cannot tell them apart (one is not known, or both fall in one minute), each label says its place among the
// vaults of that name, ordered by vault id, and how many; and the comparison runs over every vault this device lists,
// not only the choices a picker offers.
import { createElement } from "react";
import { renderToStaticMarkup } from "react-dom/server";
import { describe, expect, it } from "vitest";
import type { VaultInfo, VaultStore } from "../vault/store";
import * as C from "./copy";
import { fill } from "./copy";
import { Editor } from "./Vault";
import { vaultLabel, vaultLabels } from "./vaultlabel";

const A = "a0000000-0000-4000-8000-000000000001";
const B = "b0000000-0000-4000-8000-000000000002";
/** The place form; the words are copy.ts SAME_NAME_NTH where the build has them. */
const nth = (name: string, place: number, of: number) => fill((C as Record<string, unknown>).SAME_NAME_NTH as string ?? "{0} ({1} of {2})", name, String(place), String(of));

/** Each vault's label among [all], in every order of [all]: the same labels whatever the order, read by id. */
function labelsInEveryOrder(all: Pick<VaultInfo, "vaultId" | "name" | "createdAt">[]): Map<string, string>[] {
  return [all, [...all].reverse()].map((list) => new Map(list.map((v) => [v.vaultId, vaultLabel(v, list)] as const)));
}

describe("(a) two look-alike vaults with no made time", () => {
  for (const [why, other] of [["written alike", "Family"], ["with a zero-width space", "Family\u200b"], ["with a combining grapheme joiner", "Family\u034f"]] as const) {
    it(`"Family" and "Family" ${why}: two labels, each with its place by vault id, in any order`, () => {
      const all = [{ vaultId: B, name: other }, { vaultId: A, name: "Family" }];
      for (const labels of labelsInEveryOrder(all)) {
        expect(labels.get(A)).toBe(nth("Family", 1, 2));
        expect(labels.get(B)).toBe(nth(other === "Family\u034f" ? other : "Family", 2, 2));
        expect(labels.get(A)).not.toBe(labels.get(B));
      }
      expect(vaultLabels(all).get(A)).toBe(nth("Family", 1, 2));
    });
  }

  it("one made time known and one not: the place form for both", () => {
    const all = [{ vaultId: A, name: "Family", createdAt: Date.UTC(2026, 10, 16, 21, 31) }, { vaultId: B, name: "Family\u200b" }];
    for (const labels of labelsInEveryOrder(all)) expect([labels.get(A), labels.get(B)]).toEqual([nth("Family", 1, 2), nth("Family", 2, 2)]);
  });
});

describe("(b) two look-alike vaults made in one minute", () => {
  it("the same minute reads the same, so each says its place, in any order", () => {
    const all = [
      { vaultId: B, name: "Family\u200b", createdAt: Date.UTC(2026, 10, 16, 21, 31, 40) },
      { vaultId: A, name: "Family", createdAt: Date.UTC(2026, 10, 16, 21, 31, 5) },
    ];
    for (const labels of labelsInEveryOrder(all)) expect([labels.get(A), labels.get(B)]).toEqual([nth("Family", 1, 2), nth("Family", 2, 2)]);
  });

  it("control: two made times in different minutes keep the made form", () => {
    const all = [{ vaultId: A, name: "Family", createdAt: Date.UTC(2026, 10, 16, 21, 31) }, { vaultId: B, name: "Family\u200b", createdAt: Date.UTC(2026, 10, 16, 21, 32) }];
    for (const labels of labelsInEveryOrder(all)) {
      expect(labels.get(A)).toMatch(/^Family \(made .+\)$/);
      expect(labels.get(B)).toMatch(/^Family \(made .+\)$/);
      expect(labels.get(A)).not.toBe(labels.get(B));
    }
  });
});

describe("(c) a look-alike of a vault the device lists but the picker does not offer", () => {
  const PERSONAL = "c0000000-0000-4000-8000-000000000003";
  const personal: VaultInfo = { vaultId: PERSONAL, type: "personal", name: "Personal", role: "owner" } as VaultInfo;
  // The person's own "Family", where they only read (no choice in the picker), and another owner's look-alike they write to.
  const own: VaultInfo = { vaultId: A, type: "shared", name: "Family", role: "reader" } as VaultInfo;
  const lookalike: VaultInfo = { vaultId: B, type: "shared", name: "Family\u200b", role: "writer" } as VaultInfo;

  /** The new-item editor's vault picker, offered [choices], over a store that lists [listed]: each option's text. */
  function pickerOptions(choices: VaultInfo[], listed: VaultInfo[]): string[] {
    const store = { vaults: () => listed } as unknown as VaultStore;
    const html = renderToStaticMarkup(createElement(Editor, {
      initial: { type: "login", name: "" }, policy: null, vaultChoices: choices, ownsTarget: () => true,
      onSave: async () => {}, onCancel: () => {}, store,
    }));
    return [...html.matchAll(/<option value="[^"]*"[^>]*>([^<]*)<\/option>/g)].map((m) => m[1]!.replace(/&amp;/g, "&").replace(/&#x27;/g, "'"));
  }

  it("the look-alike option says its place among the two vaults of that name, the unoffered one counted", () => {
    const options = pickerOptions([personal, lookalike], [personal, own, lookalike]);
    expect(options).toEqual(["Personal · Yours", `${C.VAULT_OPTION_SHARED} ${nth("Family", 2, 2)} · Owned by someone you're not connected with`]);
  });

  it("control: with no look-alike listed, the option is the plain name", () => {
    expect(pickerOptions([personal, lookalike], [personal, lookalike])).toEqual(["Personal · Yours", `${C.VAULT_OPTION_SHARED} Family · Owned by someone you're not connected with`]);
  });
});
