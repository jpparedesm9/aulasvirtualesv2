import type { CancelOrigin } from '@/lib/billing/types';

export type PendingCancellationKind = 'MEMBERSHIP' | 'PLAN' | 'LATE_CHARGE';

/** Fila de `GET /api/platform/billing/pending-cancellations`. `origin` es nulo en los cobros tardíos. */
export interface PendingCancellation {
  kind: PendingCancellationKind; tenantId: string; tenantName: string; subscriptionId: string | null; requestedAt: string; origin: CancelOrigin | null; ageHours: number;
}

/** Desde cuántas horas una baja sin confirmar se destaca en la lista. */
export const PENDING_CANCELLATION_OVERDUE_HOURS = 24;
