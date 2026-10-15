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

/**
 * El cuerpo lleva el destino (cuenta bancaria) en claro: `gcTime: 0` evita que el caché de mutaciones conserve las variables tras el envío
 * (por defecto durarían 5 min en memoria), y quien llama hace `reset()` al terminar.
 */
export function useRequestWithdrawal() { return useApiMutation((body: WithdrawalRequestBody) => withdrawalsApi.request(body), invalidate, { gcTime: 0 }); }
export function useCancelWithdrawal() { return useApiMutation((id: string) => withdrawalsApi.cancel(id), invalidate); }
