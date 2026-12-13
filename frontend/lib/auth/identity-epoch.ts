/**
 * Counts how many times "who is signed in" has changed in this tab (impersonation start/stop, sign-out). A request
 * for the caller's permissions remembers the count when it starts; if the count moved before the answer arrived,
 * the answer belongs to the previous identity and must never be shown as the current one's.
 */
let epoch = 0

export function currentIdentityEpoch(): number {
  return epoch
}

export function bumpIdentityEpoch(): void {
  epoch += 1
}
