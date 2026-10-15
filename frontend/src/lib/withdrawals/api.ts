import { api } from '@/lib/api/client';
import { HISTORY_SIZE } from './keys';
import type { WithdrawalRequestBody, WithdrawalSummary, WithdrawalView } from './types';

export const withdrawalsApi = {
  summary: () => api.get<WithdrawalSummary>('tenant/withdrawals/summary'),
  history: (page = 0) => api.get<WithdrawalView[]>(`tenant/withdrawals?page=${page}&size=${HISTORY_SIZE}`),
  request: (body: WithdrawalRequestBody) => api.post<WithdrawalView>('tenant/withdrawals', body),
  cancel: (id: string) => api.post<WithdrawalView>(`tenant/withdrawals/${encodeURIComponent(id)}/cancel`, {}),
};
