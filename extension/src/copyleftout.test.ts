// node --test. The save's result line when the other version's conflict copy landed with attached files left out
// because the server no longer holds them. Each form byte for byte: one file named, one file with no name, several
// named, several with not every name known, an item with no name to show, a one-time code add; the parts read as the
// line, and every name is a slot.
import { strict as assert } from "node:assert";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import { copyLeftOutLine, copyLeftOutParts, copyNoticeLines, copyToastLine, copyWaitsLine } from "./saveoffer.ts";
import { conflictCopyKey, usageKey } from "./crypto.ts";

test("ONE, file name known", () => {
  assert.equal(
    copyLeftOutLine("save", "shop", ["receipt.png"]),
    "Saved. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out its attached file “receipt.png”: the server no longer holds it for you.",
  );
});

test("ONE, no file name", () => {
  const want = "Saved. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out 1 attached file: the server no longer holds it for you.";
  assert.equal(copyLeftOutLine("save", "shop", [null]), want);
  assert.equal(copyLeftOutLine("save", "shop", ["  \u200B "]), want, "a name with nothing to show is no name");
});

test("MANY, every file name known: each in curly quotes, joined with commas and a last and", () => {
  assert.equal(
    copyLeftOutLine("save", "shop", ["a.pdf", "b.png", "c.txt"]),
    "Saved. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out 3 attached files because the server no longer holds them for you: “a.pdf”, “b.png” and “c.txt”.",
  );
  assert.equal(
    copyLeftOutLine("save", "shop", ["a.pdf", "b.png"]),
    "Saved. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out 2 attached files because the server no longer holds them for you: “a.pdf” and “b.png”.",
  );
});

test("MANY, not every name known: the count-only form, so no list is partial", () => {
  assert.equal(
    copyLeftOutLine("save", "shop", ["a.pdf", null]),
    "Saved. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out 2 attached files: the server no longer holds them for you.",
  );
});

test("ITEM NAME BLANK: It also changed elsewhere, in every form", () => {
  assert.equal(
    copyLeftOutLine("save", "", ["receipt.png"]),
    "Saved. It also changed elsewhere, so andvari kept the other version as a copy, but left out its attached file “receipt.png”: the server no longer holds it for you.",
  );
  assert.equal(
    copyLeftOutLine("save", " \u202E ", ["a.pdf", "b.png"]),
    "Saved. It also changed elsewhere, so andvari kept the other version as a copy, but left out 2 attached files because the server no longer holds them for you: “a.pdf” and “b.png”.",
  );
});

test("ONE-TIME CODE ADD: One-time code added. in place of Saved., with the other swaps", () => {
  assert.equal(
    copyLeftOutLine("totp", "shop", ["receipt.png"]),
    "One-time code added. “shop” also changed elsewhere, so andvari kept the other version as a copy, but left out its attached file “receipt.png”: the server no longer holds it for you.",
  );
  assert.equal(
    copyLeftOutLine("totp", "", [null, null]),
    "One-time code added. It also changed elsewhere, so andvari kept the other version as a copy, but left out 2 attached files: the server no longer holds them for you.",
  );
});

test("names are read as the banner reads names: unseen characters out, long names cut, each name its own slot", () => {
  const long = "x".repeat(80);
  const parts = copyLeftOutParts({ kind: "save", itemName: `sh\u200Bop`, fileNames: [long, "b\u202E.png"] });
  const slots = parts.filter((p) => p.hl && p.slot !== undefined).map((p) => p.slot!.value);
  assert.deepEqual(slots, ["shop", "2", `${"x".repeat(60)}…`, "b.png"]);
  assert.equal(parts.map((p) => p.text).join(""), copyLeftOutLine("save", "sh\u200Bop", [long, "b\u202E.png"]));
});

test("the popup's notices are worded by the same call, one line each", () => {
  assert.deepEqual(copyNoticeLines(undefined), []);
  assert.deepEqual(copyNoticeLines([{ kind: "save", itemName: "shop", fileNames: ["receipt.png"] }]), [copyLeftOutLine("save", "shop", ["receipt.png"])]);
});

// The stored-copy and the memory-only waiting lines, byte for byte (the popup's named forms, and the swaps).
const W3 = "Saved. “shop” also changed elsewhere, so andvari is saving the other version as a copy. The server hasn't taken the copy yet: andvari is holding it in this browser and keeps trying to send it. Stay signed in to andvari in this browser until it's sent.";
const W4 = "Saved. “shop” also changed elsewhere, so andvari is trying to save the other version as a copy. The server hasn't taken it yet, and andvari can't store it in this browser, so it may be lost before it's sent.";
const P4 = "The other version is still in “shop”'s history in the web vault and the andvari apps.";

test("the stored-copy line in the popup: named; with no item name to show; after a one-time code add", () => {
  assert.equal(copyWaitsLine({ kind: "save", itemName: "shop", inMemoryOnly: false }), W3);
  assert.equal(copyWaitsLine({ kind: "save", itemName: "", inMemoryOnly: false }), W3.replace(" “shop” also changed elsewhere", " It also changed elsewhere"));
  assert.equal(copyWaitsLine({ kind: "totp", itemName: "shop", inMemoryOnly: false }), W3.replace("Saved.", "One-time code added."));
});

test("the memory-only line in the popup: only for a copy held in memory only, named with its pointer; with no item name to show, no pointer", () => {
  assert.equal(copyWaitsLine({ kind: "save", itemName: "shop", inMemoryOnly: true }), `${W4} ${P4}`);
  assert.equal(copyWaitsLine({ kind: "save", itemName: "", inMemoryOnly: true }), W4.replace(" “shop” also changed elsewhere", " It also changed elsewhere"));
  assert.equal(copyWaitsLine({ kind: "totp", itemName: "shop", inMemoryOnly: true }), `${W4.replace("Saved.", "One-time code added.")} ${P4}`);
  assert.ok(!copyWaitsLine({ kind: "save", itemName: "shop", inMemoryOnly: true }).includes("holding it in this browser"), "never the stored-copy line then");
  assert.ok(!copyWaitsLine({ kind: "save", itemName: "shop", inMemoryOnly: false }).includes("can't store it"), "and the memory-only line never for a stored copy");
});

test("the in-page toast never carries an item name or a file name: blank-name forms, the left-out line without file names, the memory-only line without its pointer", () => {
  const blank = (s: string) => s.replace(" “shop” also changed elsewhere", " It also changed elsewhere");
  assert.equal(copyToastLine({ state: "leftOut", count: 1 }), "Saved. It also changed elsewhere, so andvari kept the other version as a copy, but left out 1 attached file: the server no longer holds it for you.");
  assert.equal(copyToastLine({ state: "leftOut", count: 3 }), "Saved. It also changed elsewhere, so andvari kept the other version as a copy, but left out 3 attached files: the server no longer holds them for you.");
  assert.equal(copyToastLine({ state: "waits", inMemoryOnly: false }), blank(W3));
  assert.equal(copyToastLine({ state: "waits", inMemoryOnly: true }), blank(W4));
  for (const t of [{ state: "leftOut", count: 1 }, { state: "leftOut", count: 2 }, { state: "waits", inMemoryOnly: false }, { state: "waits", inMemoryOnly: true }] as const) {
    const line = copyToastLine(t);
    assert.ok(!line.includes("“") && !line.includes("history"), `no name, no pointer: ${line}`);
  }
});

test("the held copy's key has a derivation label of its own, shared with no other key", () => {
  const vk = new Uint8Array(32).fill(7);
  assert.notDeepEqual(conflictCopyKey(vk), usageKey(vk));
  const src = readFileSync(new URL("./crypto.ts", import.meta.url), "utf8");
  const labels = [...src.matchAll(/hkdfSha256\([^)]*utf8\("([^"]+)"\)/g)].map((m) => m[1]);
  assert.ok(labels.includes("andvari/v1|ext-conflict-copy"), labels.join(", "));
  assert.equal(new Set(labels).size, labels.length, `every label once: ${labels.join(", ")}`);
  assert.equal(labels.filter((l) => l === "andvari/v1|ext-conflict-copy").length, 1, "derived under it once");
});
