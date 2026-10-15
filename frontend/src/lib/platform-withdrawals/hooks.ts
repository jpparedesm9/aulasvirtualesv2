'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformWithdrawalsApi, type UnifiedPaymentsParams, type WithdrawalQueueParams } from './api';
import { ledgerKey, unifiedPaymentsKey, withdrawalCountsKey, withdrawalDetailKey, withdrawalQueueKey } from './keys';
import type { PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';

const STALE = 30_000;

export function useWithdrawalQueue(params: WithdrawalQueueParams, initialData?: PlatformWithdrawalRow[]) {
  return useQuery({ queryKey: withdrawalQueueKey(params), queryFn: () => platformWithdrawalsApi.list(params), initialData, staleTime: STALE });
}

/** Píldora del menú y tarjetas de la cola. Sin reintentos: si falla, simplemente no hay píldora. Una respuesta vacía cuenta como cero. */
export function useWithdrawalCounts(initialData?: WithdrawalCounts) {
  return useQuery({
    queryKey: withdrawalCountsKey, initialData, staleTime: 60_000, retry: false,
    queryFn: async () => (await platformWithdrawalsApi.counts()) ?? { requested: 0, approved: 0 },
  });
}

/**
 * Cada GET del detalle descifra el destino y deja una entrada de auditoría: nunca se vuelve a pedir solo (sin caducidad ni foco).
 * Tras una acción se actualiza la fila en la caché en lugar de volver a pedir el detalle.
 */
export function useWithdrawalDetail(id: string, initialData: PlatformWithdrawalDetail) {
  return useQuery({ queryKey: withdrawalDetailKey(id), queryFn: () => platformWithdrawalsApi.detail(id), initialData, staleTime: Infinity, refetchOnWindowFocus: false });
}

function useWithdrawalAction<TIn>(id: string, fn: (input: TIn) => Promise<PlatformWithdrawalRow>) {
  const qc = useQueryClient();
  return useApiMutation(fn, [withdrawalQueueKey(), withdrawalCountsKey, unifiedPaymentsKey()], {
    onSuccess: (row) => { qc.setQueryData<PlatformWithdrawalDetail>(withdrawalDetailKey(id), (old) => (old ? { ...old, withdrawal: row } : old)); },
  });
}

export function useApproveWithdrawal(id: string) { return useWithdrawalAction<void>(id, () => platformWithdrawalsApi.approve(id)); }
export function useRejectWithdrawal(id: string) { return useWithdrawalAction<string>(id, (reason) => platformWithdrawalsApi.reject(id, reason)); }
export function useMarkWithdrawalPaid(id: string) { return useWithdrawalAction<string>(id, (reference) => platformWithdrawalsApi.paid(id, reference)); }

export function useUnifiedPayments(params: UnifiedPaymentsParams, initialData?: PaymentsPage, enabled = true) {
  return useQuery({ queryKey: unifiedPaymentsKey(params), queryFn: () => platformWithdrawalsApi.payments(params), initialData, staleTime: STALE, enabled });
}

export function useTenantLedger(tenantId: string, initialData?: TenantLedgerView) {
  return useQuery({ queryKey: ledgerKey(tenantId), queryFn: () => platformWithdrawalsApi.ledger(tenantId), initialData, staleTime: STALE });
}
