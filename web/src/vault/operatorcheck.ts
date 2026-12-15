import { OperatorRefusedError } from "../api/client";
import type { AccountKeysV2 } from "../api/wire";
import { type AccountOpenResult, openAccount } from "./accountopen";
import { cardNamesOperator, type PinStore } from "./pinstore";

/**
 * The web never holds the operator account: the account that the card this browser stores for the origin names as the
 * operator. This is the one check of it, which every road, every opening of an account's keys and the transport ask. It
 * reads the card from this browser's storage at the moment it is asked (the pin store's state(): the card in force, or
 * the one kept under a fork), as every tab of this browser stores it: a card another tab stored a moment ago counts, and
 * no tab's own copy of an earlier card stands in for it. True when that card names [userId]; for any other account it
 * says no, so the roads of a member are unchanged.
 */
export function storedCardNamesOperator(pins: Pick<PinStore, "state">, origin: string, userId: string): boolean {
  const st = pins.state(origin);
  return cardNamesOperator(st.kind === "pinned" || st.kind === "forked" ? st.pin : null, userId);
}

/** The one check for [origin], as an opening of an account's keys and the transport ask it: with the account at hand. */
export function operatorCheckAt(pins: Pick<PinStore, "state">, origin: string): (userId: string) => boolean {
  return (userId) => storedCardNamesOperator(pins, origin, userId);
}

/**
 * An opening of [userId]'s keys behind the one check ([operator]): for the account the stored card names as the operator,
 * [uvk] is wiped and nothing is opened, nor even handed to {@link openAccount} (`operator`). The check is read here with
 * nothing awaited between it and openAccount, which reads it again, first, before its own open.
 */
export async function openAccountUnlessOperator(
  operator: (userId: string) => boolean,
  userId: string,
  uvk: Uint8Array,
  keys: AccountKeysV2,
  pinnedInstanceId: string,
  knownIdentityPub: Uint8Array | null,
): Promise<AccountOpenResult | { readonly kind: "operator" }> {
  if (operator(userId)) {
    uvk.fill(0);
    return { kind: "operator" };
  }
  try {
    return await openAccount(userId, uvk, keys, pinnedInstanceId, knownIdentityPub, operator);
  } catch (e) {
    if (e instanceof OperatorRefusedError) return { kind: "operator" };
    throw e;
  }
}
