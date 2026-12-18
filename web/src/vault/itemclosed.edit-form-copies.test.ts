import { afterEach, describe, expect, it, vi } from "vitest";
import type { ItemDoc } from "../api/types";
import { editFormOf, keptFields } from "./itemclosed";

/**
 * The editor's copy of an item is built without ever copying a hidden value: no structured copy made while it is built
 * holds a password, an old password, a one-time code key, a note, a card number or code, a passkey's private key or a
 * file key. Such a copy would stay in memory, unwiped, after the editor's copy dropped it.
 */

const HIDDEN = ["pw-now1", "pw-old1", "JBSWY3DP", "note-n1", "4111111111111111", "737", "pk-priv1", "fk-file1"];

const login: ItemDoc = {
  type: "login",
  name: "Bank",
  login: {
    username: "ana",
    password: "pw-now1",
    totp: "JBSWY3DP",
    uris: ["https://bank.example.com"],
    history: [{ password: "pw-old1", changedAt: 1 }],
    passkey: { credentialId: "c1", rpId: "bank.example.com", userHandle: "u1", userName: "ana", alg: -7, createdAt: 1, privateKey: "pk-priv1" },
  },
  notes: "note-n1",
  attachments: [{ id: "a1", name: "scan.pdf", size: 3, fileKey: "fk-file1" }],
} as unknown as ItemDoc;

const card: ItemDoc = {
  type: "card",
  name: "Visa",
  card: { cardholderName: "Ana", number: "4111111111111111", securityCode: "737", expMonth: "01", expYear: "2030", brand: "visa" },
} as unknown as ItemDoc;

/** Every string value anywhere in [v], to a bounded depth. */
function stringsIn(v: unknown, depth = 0, out: string[] = []): string[] {
  if (depth > 8) return out;
  if (typeof v === "string") out.push(v);
  else if (Array.isArray(v)) for (const x of v) stringsIn(x, depth + 1, out);
  else if (v !== null && typeof v === "object") for (const x of Object.values(v)) stringsIn(x, depth + 1, out);
  return out;
}

describe("the editor's copy copies no hidden value", () => {
  afterEach(() => vi.restoreAllMocks());

  for (const [what, doc] of [["a login", login], ["a card", card]] as const) {
    it(`${what}: no structured copy holds a hidden value`, () => {
      const copies = vi.spyOn(globalThis, "structuredClone");
      const form = editFormOf(doc);
      const copied = copies.mock.calls.flatMap((c) => stringsIn(c[0]));
      expect(copied.filter((s) => HIDDEN.includes(s)), "a hidden value was copied").toEqual([]);
      // The form itself still holds none of them, and names the hidden fields as kept.
      expect(stringsIn(form).filter((s) => HIDDEN.includes(s))).toEqual([]);
      expect(keptFields(form).length).toBeGreaterThan(0);
    });
  }

  it("a login's form keeps what the editor shows", () => {
    const form = editFormOf(login) as unknown as { name: string; login: { username: string; uris: string[]; passkey: { rpId: string; privateKey: string } }; attachments: { id: string; fileKey: string }[] };
    expect(form.name).toBe("Bank");
    expect(form.login.username).toBe("ana");
    expect(form.login.uris).toEqual(["https://bank.example.com"]);
    expect(form.login.passkey.rpId).toBe("bank.example.com");
    expect(form.login.passkey.privateKey).toBe("");
    expect(form.attachments[0]).toEqual({ id: "a1", name: "scan.pdf", size: 3, fileKey: "" });
  });
});
