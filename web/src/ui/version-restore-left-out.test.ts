import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { fill, VERSION_RESTORE_FILE_LEFT_OUT, VERSION_RESTORE_FILES_LEFT_OUT, versionRestoreLeftOutText } from "./copy";

/**
 * After a restore of an earlier version that left files out (the server no longer held them), the vault says so, with
 * the item's name and, where more than the one file the version named, how many. Nothing is said when no file was left
 * out. The form is chosen by versionRestoreLeftOutText; the history's restore handler and the vault's line are component
 * closures, so their use of the store's count is pinned on the source.
 */
const here = (p: string) => fileURLToPath(new URL(p, import.meta.url));
const vaultTsx = readFileSync(here("./Vault.tsx"), "utf8");

describe("the line after a version restore that left files out", () => {
  it("the version named one file and it was left out: the one-file form, with the item's name", () => {
    expect(versionRestoreLeftOutText("Locker", 1, 1)).toBe(fill(VERSION_RESTORE_FILE_LEFT_OUT, "Locker"));
  });

  it("one of two files left out: the counted form, with the item's name and the count", () => {
    expect(versionRestoreLeftOutText("Locker", 2, 1)).toBe(fill(VERSION_RESTORE_FILES_LEFT_OUT, "Locker", "1"));
  });

  it("every one of several files left out: the counted form, with the count", () => {
    expect(versionRestoreLeftOutText("Locker", 3, 3)).toBe(fill(VERSION_RESTORE_FILES_LEFT_OUT, "Locker", "3"));
  });

  it("the words say the server no longer holds the file for you, in both forms", () => {
    expect(versionRestoreLeftOutText("Locker", 1, 1)).toBe("Restored that version of “Locker” without its attached file: the server no longer holds it for you.");
    expect(versionRestoreLeftOutText("Locker", 3, 2)).toBe("Restored that version of “Locker” without 2 of its attached files: the server no longer holds them for you.");
  });

  it("no file left out: nothing is said", () => {
    expect(versionRestoreLeftOutText("Locker", 2, 0)).toBeNull();
    expect(versionRestoreLeftOutText("Locker", 1, 0)).toBeNull();
    expect(versionRestoreLeftOutText("Locker", 0, 0)).toBeNull();
  });

  it("each form holds the item's name and the counted form the count, filled once", () => {
    const one = versionRestoreLeftOutText("Locker", 1, 1)!;
    const many = versionRestoreLeftOutText("Locker", 4, 2)!;
    expect(one).toContain("“Locker”");
    expect(one).not.toMatch(/\{\d\}/);
    expect(many).toContain("“Locker”");
    expect(many).toContain(" 2 ");
    expect(many).not.toMatch(/\{\d\}/);
  });
});

describe("the vault shows the line from the version restore's count", () => {
  const start = vaultTsx.indexOf("function ItemHistory(");
  const end = vaultTsx.indexOf("\nfunction ", start + 1);
  const history = vaultTsx.slice(start, end);

  it("the history's restore chooses the line from the store's count and the files the version named", () => {
    expect(start).toBeGreaterThan(-1);
    expect(history).toContain("const named = store.openItemVersion(item.itemId, item.vaultId, v.rev)?.attachments?.length ?? 0;");
    expect(history).toContain("const { filesLeftOut } = await store.restoreItemVersion(item.itemId, item.vaultId, v.rev);");
    expect(history).toContain("onRestored(versionRestoreLeftOutText(v.doc.name, named, filesLeftOut));");
  });

  it("the vault keeps the line it is handed, draws it only when there is one, and clears it with the other layers", () => {
    expect(vaultTsx).toContain("onVersionRestored={(leftOutLine) => { setVersionLeftOutLine(leftOutLine); setSelected(null); }}");
    expect(vaultTsx).toContain('{versionLeftOutLine !== null && <div className="msg info" style={{ display: "block", marginTop: 12 }} role="status">{versionLeftOutLine}</div>}');
    const close = vaultTsx.slice(vaultTsx.indexOf("const closeLayers = useCallback"), vaultTsx.indexOf("const startNew = "));
    expect(close).toContain("setVersionLeftOutLine(null);");
  });
});
