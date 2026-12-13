// The seal of an account's offline copy. A removal of the copy that keeps the held store first moves the copy's own held
// copies into the held store (vault/idbcache.ts carryHeld); where that move fails, the copy is not removed, and its
// removal stays owed until a later start makes it (ui/session.ts wipeUnderLock, vault/policywipe.ts runOnce). Until
// then the copy is sealed for the account: no store of the account, in any tab, writes into it (vault/store.ts refuses
// a change, and the copy's own connection writes nothing, vault/idbcache.ts), so the removal made later never takes a
// change that nobody was asked about.
//
// The seal has no key of its own: it is a mark inside the owed wipe's value, or the value of the mark of a removal by
// a server's rule, so it goes wherever those go (made, or the account's end). This module imports nothing, so the
// copy's connection, the store and the removals all read the one answer.

/**
 * One device-wide key per copy whose wipe was asked for in this browser and not yet made (ui/session.ts writes it). Its
 * value is a time, after the marks of what that wipe is: {@link OWED_SEALED} among them.
 */
export const WIPE_OWED_PREFIX = "andvari.wipeOwed.";

/**
 * The copies a server's policy is removing now, one device-wide key per copy (every tab reads it at once), set from the
 * moment the policy is read for that copy until it is gone or the held wipe ends. Only that copy is closed for new
 * changes: a tab of another account in the same browser goes on as before (its own policy read removes its copy).
 */
export const COPY_BEING_REMOVED_PREFIX = "andvari.copyBeingRemoved.";

/** The mark, inside an owed wipe's value, of a copy sealed until that wipe is made. */
export const OWED_SEALED = "sealed:";

/** The value of the mark of a removal by a server's rule that could not move the held copies out first: sealed. */
export const REMOVAL_SEALED = "sealed";

/** Whether [userId]'s copy is sealed now (in any tab): nothing may be written into it until its removal is made. */
export function copySealed(userId: string): boolean {
  try {
    return localStorage.getItem(WIPE_OWED_PREFIX + userId)?.includes(OWED_SEALED) === true || localStorage.getItem(COPY_BEING_REMOVED_PREFIX + userId) === REMOVAL_SEALED;
  } catch {
    return false;
  }
}
