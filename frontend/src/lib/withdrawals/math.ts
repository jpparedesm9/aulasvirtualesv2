/**
 * Function: splitWithdrawal
 *
 * Same as the backend's `WithdrawalMath.split`: commission = round(gross × pct / 100) with .5 rounding up; net = gross − commission.
 *
 * Parameters:
 *
 *    grossCents    - Gross amount in cents.
 *    commissionPct - Commission percentage.
 */
export function splitWithdrawal(grossCents: number, commissionPct: number): { commissionCents: number; netCents: number } {
  const commissionCents = Math.floor((grossCents * commissionPct + 50) / 100);
  return { commissionCents, netCents: grossCents - commissionCents };
}
