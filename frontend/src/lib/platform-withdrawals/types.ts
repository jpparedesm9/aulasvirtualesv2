import type { BankAccountType, WithdrawalMethod, WithdrawalStatus, WithdrawalView } from '@/lib/withdrawals/types';

/** Fila de la cola del portal (backend: `WithdrawalDtos.PlatformWithdrawalRow`): sin destino; `tenantAvailableCents` < 0 se marca. */
export interface PlatformWithdrawalRow extends WithdrawalView {
  tenantId: string; tenantSlug: string | null; tenantName: string | null; tenantAvailableCents: number;
}

/** Destino en claro: solo llega en el detalle, cuya lectura queda auditada. */
export interface DestinationView {
  method: WithdrawalMethod; paypalEmail: string | null; holderName: string | null; bankName: string | null; country: string | null;
  accountType: BankAccountType | null; accountNumber: string | null; documentId: string | null;
}

/** `action` es el estado al que pasó la solicitud o `DESTINATION_READ` (cada lectura del destino en claro queda en la línea de tiempo). */
export interface WithdrawalEventView {
  action: WithdrawalStatus | 'DESTINATION_READ'; actorKind: 'TENANT_USER' | 'PLATFORM_USER'; actorId: string; at: string; detail: string | null;
}

/** Por qué el destino no llegó en claro: sin clave maestra en el servidor, o con otra clave / el dato alterado. */
export type DestinationIssue = 'WITHDRAWAL_UNAVAILABLE' | 'DESTINATION_UNREADABLE';

/** Si el destino no se pudo descifrar llega `destination: null` con `destinationReadable: false`: se puede rechazar, no aprobar ni pagar. */
export interface PlatformWithdrawalDetail {
  withdrawal: PlatformWithdrawalRow; destination: DestinationView | null; destinationReadable: boolean; destinationIssue: DestinationIssue | null;
  tenantPendingCents: number; events: WithdrawalEventView[];
}

export interface WithdrawalCounts { requested: number; approved: number }

export const PAYMENT_TYPES = ['PLATFORM_PLAN', 'ADDON_PACK', 'MEMBERSHIP', 'REFUND', 'WITHDRAWAL'] as const;
export type PaymentType = (typeof PAYMENT_TYPES)[number];

/** Procesadores de cobro (`billing_payment.provider`): los que acepta el filtro `provider` de `GET /api/platform/payments`. */
export const PAYMENT_PROVIDERS = ['PAYPAL', 'PAGOPLUX'] as const;
export type PaymentProvider = (typeof PAYMENT_PROVIDERS)[number];

/**
 * Movimiento del historial unificado: importe con el signo de la caja de la plataforma (cobros +, reembolsos y retiros −).
 * `status` es el de la fuente: estado del cobro, de la solicitud de retiro o `REFUNDED`/tipo de asiento en los reembolsos.
 * `provider` es el del cobro (un reembolso lleva el de su pago); nulo en los retiros, que no son cobros de ningún procesador.
 */
export interface UnifiedPaymentRow {
  type: PaymentType; id: string; tenantId: string; tenantSlug: string; at: string; amountCents: number; commissionCents: number | null;
  reference: string | null; status: string; provider: PaymentProvider | null;
}

/** Cuerpo de `POST /api/platform/payments/{id}/manual-refund`: `amountCents` en centavos (1..lo que queda), `reference` 1..100 y `note` 1..500. */
export interface ManualRefundBody { amountCents: number; reference: string; note: string }

/** Lo reembolsado del pago en total tras la petición y lo que aún queda por reembolsar. */
export interface ManualRefundResult { paymentId: string; refundedCents: number; remainingCents: number }

export interface PaymentTotals {
  platformPlanCents: number; addonPackCents: number; membershipCents: number; refundCents: number; withdrawalCents: number; commissionCents: number; cashFlowCents: number;
}

export interface PaymentsPage { rows: UnifiedPaymentRow[]; totals: PaymentTotals }

export type LedgerKind = 'SALE' | 'REFUND' | 'REVERSAL' | 'WITHDRAWAL' | 'COMMISSION' | 'PROCESSOR_FEE' | 'SALE_COMMISSION' | 'COMMISSION_REFUND' | 'ADJUSTMENT';

/** Los débitos de un retiro llevan `availableAt` = 1970 (cuentan como disponibles desde siempre): la vista solo muestra fechas futuras. */
export interface LedgerRow {
  id: string; kind: LedgerKind; amountCents: number; availableAt: string; createdAt: string; paymentId: string | null; withdrawalId: string | null; note: string | null;
}

export interface TenantLedgerView { tenantId: string; slug: string; name: string; availableCents: number; pendingCents: number; entries: LedgerRow[] }
