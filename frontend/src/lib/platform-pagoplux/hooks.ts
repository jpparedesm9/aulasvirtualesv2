'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformPagoPluxApi } from './api';
import { pagoPluxInboxKey } from './keys';
import type { PagoPluxInbox } from './types';

/** Los datos llegan ya cargados por la página de servidor: `staleTime` evita pedirlos otra vez al montar. */
const STALE = 30_000;

export function usePagoPluxInbox(initialData?: PagoPluxInbox) {
  return useQuery({ queryKey: pagoPluxInboxKey, queryFn: platformPagoPluxApi.inbox, initialData, staleTime: STALE });
}

/** Cada acción que sale bien relee la bandeja antes de resolver: el aviso o el pedido tratado ya no aparece. */
export function useLinkInboxEvent() {
  return useApiMutation((v: { eventId: string; intentId: string }) => platformPagoPluxApi.link(v.eventId, v.intentId), [pagoPluxInboxKey]);
}
export function useDiscardInboxEvent() {
  return useApiMutation((v: { eventId: string; note: string }) => platformPagoPluxApi.discard(v.eventId, v.note), [pagoPluxInboxKey]);
}
export function useReleaseInboxIntent() {
  return useApiMutation((intentId: string) => platformPagoPluxApi.release(intentId), [pagoPluxInboxKey]);
}
