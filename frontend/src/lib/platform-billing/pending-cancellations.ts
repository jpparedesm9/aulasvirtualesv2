import type { CancelOrigin } from '@/lib/billing/types';

/**
 * Type: PendingCancellationKind
 *
 * What is pending confirmation: a membership cancellation, a plan cancellation or a late charge.
 */
export type PendingCancellationKind = 'MEMBERSHIP' | 'PLAN' | 'LATE_CHARGE';

/**
 * Interface: PendingCancellation
 *
 * Row of `GET /api/platform/billing/pending-cancellations`. `origin` is null on late charges.
 */
export interface PendingCancellation {
  kind: PendingCancellationKind; tenantId: string; tenantName: string; subscriptionId: string | null; requestedAt: string; origin: CancelOrigin | null; ageHours: number;
}

/**
 * Constant: PENDING_CANCELLATION_OVERDUE_HOURS
 *
 * After how many hours an unconfirmed cancellation is highlighted in the list.
 */
export const PENDING_CANCELLATION_OVERDUE_HOURS = 24;
