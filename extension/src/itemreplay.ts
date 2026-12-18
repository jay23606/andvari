// The popup's notice of the items the per-item counter kept off in this session (the status answer's itemReplay): one
// line per vault and case, with its count, in the approved words (copy.ts ITEM_REPLAY_*). An older version kept off while
// the newer version held stays the item, and an item set aside (nothing held, so it is neither listed nor filled), are
// warnings; a deleted item that stays deleted is a plain notice. The extension has no history and no copy-out: the words
// point to the web vault and the apps. Each line ends with its Dismiss press, which hides it until the lock (the worker
// keeps that); a line the person dismissed is not said. DOM-free: the popup draws what this answers.
import * as T from "./copy.ts";
import { fillApproved } from "./errors.ts";
import { ITEM_REPLAY_DELETED, ITEM_REPLAY_OLDER } from "./itemcounter.ts";

/** One notice of the status answer: the vault, the reason, how many items, whether nothing was held for them, the name
 *  the popup shows the vault by (null where a shared vault has none it may show), and whether the person dismissed it. */
export interface ItemReplayStatus {
  readonly vaultId: string;
  readonly reason: string;
  readonly count: number;
  readonly setAside?: boolean;
  readonly vaultName?: string | null;
  readonly dismissed?: boolean;
}

/** One line of the notice, and whether it is a warning. */
export interface ItemReplayLine {
  readonly text: string;
  readonly warn: boolean;
}

/** One line as the popup draws it, with what its Dismiss tells the worker: the notice's vault and case, and the number of
 *  items the line shows. */
export interface ItemReplayShown extends ItemReplayLine {
  readonly dismiss: { readonly vaultId: string; readonly reason: string; readonly setAside: boolean; readonly count: number };
}

type Case = "older" | "setAside" | "deleted";

/** Each case's four forms: one item with no vault name, more with none, one in a named vault, more in a named vault. */
const FORMS: Record<Case, readonly [string, string, string, string]> = {
  older: [T.ITEM_REPLAY_OLDER_ONE, T.ITEM_REPLAY_OLDER_MANY, T.ITEM_REPLAY_OLDER_VAULT_ONE, T.ITEM_REPLAY_OLDER_VAULT_MANY],
  setAside: [T.ITEM_REPLAY_SET_ASIDE_ONE, T.ITEM_REPLAY_SET_ASIDE_MANY, T.ITEM_REPLAY_SET_ASIDE_VAULT_ONE, T.ITEM_REPLAY_SET_ASIDE_VAULT_MANY],
  deleted: [T.ITEM_REPLAY_DELETED_ONE, T.ITEM_REPLAY_DELETED_MANY, T.ITEM_REPLAY_DELETED_VAULT_ONE, T.ITEM_REPLAY_DELETED_VAULT_MANY],
};

/** The case a notice says: an older version with the newer one held, one set aside, or a deleted item; null for any
 *  other reason (the extension makes no conflict copy on a pull, so it never says one). */
function caseOf(n: ItemReplayStatus): Case | null {
  if (n.reason === ITEM_REPLAY_OLDER) return n.setAside === true ? "setAside" : "older";
  return n.reason === ITEM_REPLAY_DELETED ? "deleted" : null;
}

/**
 * The lines of [notices], one per vault and case in the order each first came, each with what its Dismiss tells the
 * worker. The worker counts each item once in the one notice of its vault and case, so a second notice of the same vault
 * and case never adds to the first: the line says the larger count. One item in a vault with a name to show names the
 * vault; more name their count and the vault; a vault with no name to show is said without one. A notice the person
 * dismissed says nothing, nor does a count below one, or a reason this notice has no words for.
 */
export function itemReplayShown(notices: readonly ItemReplayStatus[] | undefined): ItemReplayShown[] {
  const lines = new Map<string, { kind: Case; n: ItemReplayStatus; name: string | null }>();
  for (const n of notices ?? []) {
    const kind = caseOf(n);
    if (kind === null || n.dismissed === true || !Number.isSafeInteger(n.count) || n.count < 1) continue;
    const key = `${n.vaultId}|${kind}`;
    const was = lines.get(key);
    if (was === undefined || n.count > was.n.count) lines.set(key, { kind, n, name: was?.name ?? n.vaultName ?? null });
  }
  return [...lines.values()].map(({ kind, n, name }) => {
    const count = n.count;
    const [one, many, vaultOne, vaultMany] = FORMS[kind];
    const text = name === null ? (count === 1 ? one : fillApproved(many, String(count))) : count === 1 ? fillApproved(vaultOne, name) : fillApproved(vaultMany, String(count), name);
    return { text, warn: kind !== "deleted", dismiss: { vaultId: n.vaultId, reason: n.reason, setAside: n.setAside === true, count } };
  });
}

/** The words and tone of each line of [notices] ({@link itemReplayShown}). */
export function itemReplayLines(notices: readonly ItemReplayStatus[] | undefined): ItemReplayLine[] {
  return itemReplayShown(notices).map(({ text, warn }) => ({ text, warn }));
}
