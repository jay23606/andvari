import { choosable, type ListedVault, type SaveVaultRow, vaultRowLines } from "./savevault";

/**
 * The vault rows of the toolbar popup's switch and of the options page's default (savevault.ts): one radio per row, the
 * personal row first, every shared row with its "Shared vault ·" line, which also tells apart rows whose names read the
 * same ({@link vaultRowLines}); a greyed row is listed with its reason and cannot be chosen. Text only (textContent),
 * never markup.
 */
export function renderVaultRows(list: HTMLElement, rows: readonly SaveVaultRow[], selected: string | null, onPick: (vaultId: string) => void, listed: readonly ListedVault[] = []): void {
  const drawn = vaultRowLines(rows, listed);
  const made = rows.map((r, i) => {
    const lines = drawn[i]!;
    const b = document.createElement("button");
    b.type = "button";
    b.className = choosable(r.reason) ? "vault-row" : "vault-row greyed";
    b.setAttribute("role", "radio");
    b.setAttribute("aria-checked", String(r.vaultId === selected));
    b.dataset.vaultId = r.vaultId;
    const first = document.createElement("span");
    first.className = "vault-row-name";
    first.textContent = lines.first;
    b.appendChild(first);
    // The owner line (savevault.ts ownerLine) and the kind line, each its own line, in the vault-row-line style.
    for (const text of lines.second === null ? [] : lines.second.split("\n")) {
      const line = document.createElement("span");
      line.className = "vault-row-line muted";
      line.textContent = text;
      b.appendChild(line);
    }
    if (!choosable(r.reason)) {
      b.disabled = true;
      b.setAttribute("aria-disabled", "true");
    } else {
      b.addEventListener("click", () => {
        if (r.vaultId !== selected) onPick(r.vaultId);
      });
    }
    return b;
  });
  list.replaceChildren(...made);
}
