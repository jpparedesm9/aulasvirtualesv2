import { api } from '@/lib/api/client';
import { qs } from '@/lib/platform-billing/query';
import type { WithdrawalStatus } from '@/lib/withdrawals/types';
import { LEDGER_PAGE_SIZE } from './keys';
import type { ManualRefundBody, ManualRefundResult, PaymentProvider, PaymentType, PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';

/** El backend topa `size` en 100 (por defecto 50): el cliente nunca pide más. */
export interface WithdrawalQueueParams { status?: WithdrawalStatus; tenantId?: string; page?: number; size?: number }
export interface UnifiedPaymentsParams { type?: PaymentType; provider?: PaymentProvider; tenantId?: string; from?: string; to?: string; page?: number; size?: number }

const enc = encodeURIComponent;

/** El backend topa `size` en 100 (por defecto 50): nunca se pide una página mayor. */
const clampSize = (size: number | undefined) => Math.max(1, Math.min(size ?? 50, 100));

/** Cliente del portal de retiros y pagos (BFF → `/api/platform/{withdrawals,payments,ledger}`, solo PLATFORM_ADMIN). */
export const platformWithdrawalsApi = {
  list: (params: WithdrawalQueueParams = {}) => api.get<PlatformWithdrawalRow[]>(`platform/withdrawals${qs({ ...params, size: clampSize(params.size) })}`),
  counts: () => api.get<WithdrawalCounts>('platform/withdrawals/counts'),
  detail: (id: string) => api.get<PlatformWithdrawalDetail>(`platform/withdrawals/${enc(id)}`),
  approve: (id: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/approve`, {}),
  reject: (id: string, reason: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/reject`, { reason }),
  paid: (id: string, reference: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/paid`, { reference }),
  payments: (params: UnifiedPaymentsParams = {}) => api.get<PaymentsPage>(`platform/payments${qs({ ...params, size: clampSize(params.size) })}`),
  /** Asienta un reembolso hecho fuera de la aplicación (solo membresías cobradas con PagoPlux). 409: referencia repetida o importe por encima de lo que queda. */
  manualRefund: (paymentId: string, body: ManualRefundBody) => api.post<ManualRefundResult>(`platform/payments/${enc(paymentId)}/manual-refund`, body),
  /** Asientos paginados (el backend topa `size` en 100 y lo usa por defecto): el saldo y lo pendiente vienen siempre completos. */
  ledger: (tenantId: string, page = 0, size = LEDGER_PAGE_SIZE) => api.get<TenantLedgerView>(`platform/ledger/${enc(tenantId)}${qs({ page: page || undefined, size: size === LEDGER_PAGE_SIZE ? undefined : clampSize(size) })}`),
};
