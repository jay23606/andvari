import { type OpenedAccount, wipeOpened } from "./accountopen";

/**
 * The lock's wipe of the opened account's keys: the account key, the identity and signing private keys, the personal
 * vault key and every shared vault key the vault logs gave the session are zero-filled, so nothing of them stays in the
 * tab's memory after a lock. The Account and the shared-vault layer hold the same arrays, so this zeroes their copies
 * too.
 *
 * Order: the store is closed first (nothing new is sent), then the wipe waits until every call the session's fence still
 * has on its way, the store's own sync and queue drain, and every use of the keys held through {@link holdKeys} (the
 * usage ledger's last flush) have settled, at most {@link LOCK_WIPE_WAIT_MS}. A step that resumes after the wipe and
 * tries to seal meets the key floor (KeysGoneError) and fails, so nothing is ever sealed under a zeroed key.
 */

/** The longest a lock waits for work on its way before it zeroes the keys. */
export const LOCK_WIPE_WAIT_MS = 30_000;

interface Uses {
  count: number;
  waiters: (() => void)[];
}

const usesOf = new WeakMap<object, Uses>();

/**
 * Runs [work], a step that still opens or seals under [account]'s keys after an await, as a use of the keys that a
 * lock's wipe waits for.
 */
export async function holdKeys<T>(account: object, work: () => Promise<T>): Promise<T> {
  let uses = usesOf.get(account);
  if (uses === undefined) {
    uses = { count: 0, waiters: [] };
    usesOf.set(account, uses);
  }
  uses.count++;
  try {
    return await work();
  } finally {
    uses.count--;
    if (uses.count === 0) for (const resolve of uses.waiters.splice(0)) resolve();
  }
}

/** Resolves once no use of [account]'s keys held through {@link holdKeys} is on its way. */
export function keyUsesSettled(account: object): Promise<void> {
  const uses = usesOf.get(account);
  if (uses === undefined || uses.count === 0) return Promise.resolve();
  return new Promise((resolve) => uses.waiters.push(resolve));
}

/** The store side of a lock: its close and its settling. */
export interface ClosingStore {
  close(): void;
  settled(): Promise<void>;
}

/** The account side of a lock: the vault keys it holds, the shared vaults' included, zero-filled in place. */
export interface VaultKeyHolder {
  wipeVaultKeys(): void;
}

/**
 * Closes [store], waits for the session's work on its way (see the file comment), then zero-fills [opened]'s keys (the
 * account's ML-KEM decapsulation key among them, {@link wipeOpened}) and
 * every vault key [account] holds (the shared vaults' keys its vault logs gave it). [account] is the session's Account,
 * whose key uses are waited for.
 */
export async function wipeAtLock(store: ClosingStore, account: VaultKeyHolder, opened: OpenedAccount, waitMs: number = LOCK_WIPE_WAIT_MS): Promise<void> {
  store.close();
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    await Promise.race([
      Promise.allSettled([store.settled(), keyUsesSettled(account)]),
      new Promise<void>((resolve) => (timer = setTimeout(resolve, waitMs))),
    ]);
  } finally {
    clearTimeout(timer);
    account.wipeVaultKeys();
    wipeOpened(opened);
  }
}
