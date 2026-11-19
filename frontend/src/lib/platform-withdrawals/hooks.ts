'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformWithdrawalsApi, type UnifiedPaymentsParams, type WithdrawalQueueParams } from './api';
import { ledgerKey, ledgerRootKey, unifiedPaymentsKey, withdrawalCountsKey, withdrawalDetailKey, withdrawalQueueKey } from './keys';
import type { ManualRefundBody, PaymentsPage, PlatformWithdrawalDetail, PlatformWithdrawalRow, TenantLedgerView, WithdrawalCounts } from './types';
import type { WithdrawalStatus } from '@/lib/withdrawals/types';

const STALE = 30_000;
/** La píldora del menú se refresca despacio y solo con la pestaña visible (React Query pausa el intervalo en segundo plano). */
const COUNTS_REFETCH_MS = 120_000;
/**
 * Solo descarta la copia de React Query a los pocos segundos de salir del detalle. No borra el destino en claro de todos lados:
 * la página lo carga en el servidor (page.tsx), así que viaja en el HTML/RSC y queda en la caché del router de Next y en la caché
 * de atrás/adelante del navegador; volver atrás puede mostrarlo de nuevo sin una nueva lectura auditada.
 */
const DETAIL_GC_MS = 5_000;

export function useWithdrawalQueue(params: WithdrawalQueueParams, initialData?: PlatformWithdrawalRow[]) {
  return useQuery({ queryKey: withdrawalQueueKey(params), queryFn: () => platformWithdrawalsApi.list(params), initialData, staleTime: STALE });
}

/** Píldora del menú y tarjetas de la cola. Sin reintentos: si falla, simplemente no hay píldora. Una respuesta vacía cuenta como cero. */
export function useWithdrawalCounts(initialData?: WithdrawalCounts) {
  return useQuery({
    queryKey: withdrawalCountsKey, initialData, staleTime: 60_000, retry: false, refetchInterval: COUNTS_REFETCH_MS,
    queryFn: async () => (await platformWithdrawalsApi.counts()) ?? { requested: 0, approved: 0 },
  });
}

/**
 * Cada GET del detalle descifra el destino y deja una entrada de auditoría: nunca se vuelve a pedir solo (sin caducidad ni foco).
 * Tras una acción se actualiza la fila en la caché en lugar de volver a pedir el detalle.
 */
export function useWithdrawalDetail(id: string, initialData: PlatformWithdrawalDetail) {
  return useQuery({ queryKey: withdrawalDetailKey(id), queryFn: () => platformWithdrawalsApi.detail(id), initialData, staleTime: Infinity, gcTime: DETAIL_GC_MS, refetchOnWindowFocus: false, refetchOnReconnect: false });
}

/**
 * Una transición responde con la fila ya actualizada. En lugar de volver a pedir el detalle (cada GET descifra y audita) se
 * parcha la caché: fila nueva y una entrada en la línea de tiempo con lo que el backend registra. El saldo pendiente de la
 * institución se relee del libro mayor (no descifra nada) y los libros mayores y las listas se invalidan (Q11).
 */
function useWithdrawalAction<TIn>(id: string, call: (input: TIn) => Promise<PlatformWithdrawalRow>, eventDetail: (input: TIn) => string | null) {
  const qc = useQueryClient();
  const fn = async (input: TIn) => {
    const row = await call(input);
    qc.setQueryData<PlatformWithdrawalDetail>(withdrawalDetailKey(id), (old) => {
      if (!old) return old;
      const changed = old.withdrawal.status !== row.status;
      const at = row.paidAt ?? row.decidedAt ?? new Date().toISOString();
      const event = { action: row.status as WithdrawalStatus, actorKind: 'PLATFORM_USER' as const, actorId: '', at, detail: eventDetail(input) };
      return { ...old, withdrawal: row, events: changed ? [...old.events, event] : old.events };
    });
    void platformWithdrawalsApi.ledger(row.tenantId).then((view) => {
      if (typeof view?.pendingCents !== 'number') return;
      qc.setQueryData<PlatformWithdrawalDetail>(withdrawalDetailKey(id), (old) => (old ? { ...old, tenantPendingCents: view.pendingCents } : old));
    }).catch(() => undefined);
    return row;
  };
  return useApiMutation(fn, [withdrawalQueueKey(), withdrawalCountsKey, unifiedPaymentsKey(), ledgerRootKey]);
}

export function useApproveWithdrawal(id: string) { return useWithdrawalAction<void>(id, () => platformWithdrawalsApi.approve(id), () => null); }
export function useRejectWithdrawal(id: string) { return useWithdrawalAction<string>(id, (reason) => platformWithdrawalsApi.reject(id, reason), (reason) => reason); }
export function useMarkWithdrawalPaid(id: string) { return useWithdrawalAction<string>(id, (reference) => platformWithdrawalsApi.paid(id, reference), (reference) => reference); }

export function useUnifiedPayments(params: UnifiedPaymentsParams, initialData?: PaymentsPage, enabled = true) {
  return useQuery({ queryKey: unifiedPaymentsKey(params), queryFn: () => platformWithdrawalsApi.payments(params), initialData, staleTime: STALE, enabled });
}

/** El reembolso se asienta en el libro mayor de la institución: la lista de pagos (el pago puede pasar a «Reembolsado») y los libros se releen. */
export function useManualRefund() {
  return useApiMutation((v: { paymentId: string; body: ManualRefundBody }) => platformWithdrawalsApi.manualRefund(v.paymentId, v.body), [unifiedPaymentsKey(), ledgerRootKey]);
}

export function useTenantLedger(tenantId: string, initialData?: TenantLedgerView, page = 0) {
  return useQuery({ queryKey: ledgerKey(tenantId, page), queryFn: () => platformWithdrawalsApi.ledger(tenantId, page), initialData, staleTime: STALE });
}
