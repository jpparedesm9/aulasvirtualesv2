/**
 * Function: splitWithdrawal
 *
 * Igual que `WithdrawalMath.split` del backend: comisión = round(bruto × pct / 100) con .5 hacia arriba; neto = bruto − comisión.
 *
 * Parameters:
 *
 *    grossCents    - Importe bruto en centavos.
 *    commissionPct - Porcentaje de comisión.
 */
export function splitWithdrawal(grossCents: number, commissionPct: number): { commissionCents: number; netCents: number } {
  const commissionCents = Math.floor((grossCents * commissionPct + 50) / 100);
  return { commissionCents, netCents: grossCents - commissionCents };
}
