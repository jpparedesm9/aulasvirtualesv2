'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { withdrawalsApi } from './api';
import { withdrawalHistoryKey, withdrawalSummaryKey } from './keys';
import type { WithdrawalRequestBody, WithdrawalSummary, WithdrawalView } from './types';

export function useWithdrawalSummary(initialData?: WithdrawalSummary) {
  return useQuery({ queryKey: withdrawalSummaryKey, queryFn: withdrawalsApi.summary, initialData, staleTime: 10_000 });
}

/** `initialData` solo vale para la página 0 (la que trae la página de servidor). */
export function useWithdrawalHistory(page: number, initialData?: WithdrawalView[]) {
  return useQuery({ queryKey: withdrawalHistoryKey(page), queryFn: () => withdrawalsApi.history(page), initialData, staleTime: 10_000 });
}

/** Solicitar o cancelar cambia el saldo y el historial: se refrescan los dos. */
const invalidate = [withdrawalSummaryKey, withdrawalHistoryKey()];

export function useRequestWithdrawal() { return useApiMutation((body: WithdrawalRequestBody) => withdrawalsApi.request(body), invalidate); }
export function useCancelWithdrawal() { return useApiMutation((id: string) => withdrawalsApi.cancel(id), invalidate); }
