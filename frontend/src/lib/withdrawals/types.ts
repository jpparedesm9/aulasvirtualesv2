/**
 * File: withdrawals/types.ts
 *
 * Contrato de `/api/tenant/withdrawals` (backend: `withdrawal.internal.web.WithdrawalDtos`).
 */
export const WITHDRAWAL_STATUSES = ['REQUESTED', 'APPROVED', 'PAID', 'REJECTED', 'CANCELLED'] as const;
export type WithdrawalStatus = (typeof WITHDRAWAL_STATUSES)[number];
export type WithdrawalMethod = 'PAYPAL' | 'BANK';
export type BankAccountType = 'CHECKING' | 'SAVINGS';

export const WITHDRAWAL_STATUS_TONE: Record<WithdrawalStatus, 'warning' | 'info' | 'success' | 'danger' | 'neutral'> = {
  REQUESTED: 'warning', APPROVED: 'info', PAID: 'success', REJECTED: 'danger', CANCELLED: 'neutral',
};

/**
 * Interface: WithdrawalView
 *
 * Solicitud tal como la ve la institución: del destino solo la pista. `commissionPct` congelado al solicitar.
 */
export interface WithdrawalView {
  id: string; status: WithdrawalStatus; grossCents: number; commissionPct: number; commissionCents: number; netCents: number;
  method: WithdrawalMethod; destinationHint: string; requestedAt: string; decidedAt: string | null; paidAt: string | null;
  paidReference: string | null; rejectReason: string | null;
}

/**
 * Interface: WithdrawalSummary
 *
 * `availableCents` puede ser negativo (reembolsos posteriores a un retiro).
 */
export interface WithdrawalSummary {
  availableCents: number; pendingCents: number; minCents: number; commissionPct: number; processingHours: number; open: WithdrawalView | null;
}

export interface DestinationInput {
  paypalEmail?: string; holderName?: string; bankName?: string; country?: string; accountType?: BankAccountType; accountNumber?: string; documentId?: string;
}

/**
 * Interface: WithdrawalRequestBody
 *
 * `expectedCommissionPct`: la comisión de la vista previa; si ya no es la vigente el backend responde 409 `WITHDRAWAL_TERMS_CHANGED`.
 */
export interface WithdrawalRequestBody { amountCents: number; expectedCommissionPct: number; method: WithdrawalMethod; destination: DestinationInput }
