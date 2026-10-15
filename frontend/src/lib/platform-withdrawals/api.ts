import { api } from '@/lib/api/client';
import { qs } from '@/lib/platform-billing/query';
import type { WithdrawalStatus } from '@/lib/withdrawals/types';
import type { PaymentType, PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';

/** El backend topa `size` en 100 (por defecto 50): el cliente nunca pide más. */
export interface WithdrawalQueueParams { status?: WithdrawalStatus; tenantId?: string; page?: number; size?: number }
export interface UnifiedPaymentsParams { type?: PaymentType; tenantId?: string; from?: string; to?: string; page?: number; size?: number }

const enc = encodeURIComponent;

/** Cliente del portal de retiros y pagos (BFF → `/api/platform/{withdrawals,payments,ledger}`, solo PLATFORM_ADMIN). */
export const platformWithdrawalsApi = {
  list: (params: WithdrawalQueueParams = {}) => api.get<PlatformWithdrawalRow[]>(`platform/withdrawals${qs(params)}`),
  counts: () => api.get<WithdrawalCounts>('platform/withdrawals/counts'),
  detail: (id: string) => api.get<PlatformWithdrawalDetail>(`platform/withdrawals/${enc(id)}`),
  approve: (id: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/approve`, {}),
  reject: (id: string, reason: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/reject`, { reason }),
  paid: (id: string, reference: string) => api.post<PlatformWithdrawalRow>(`platform/withdrawals/${enc(id)}/paid`, { reference }),
  payments: (params: UnifiedPaymentsParams = {}) => api.get<PaymentsPage>(`platform/payments${qs(params)}`),
  ledger: (tenantId: string) => api.get<TenantLedgerView>(`platform/ledger/${enc(tenantId)}`),
};
