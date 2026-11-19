'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformPagoPluxApi } from './api';
import { pagoPluxInboxKey } from './keys';
import type { PagoPluxInbox, RegisterNoticeBody } from './types';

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
/** «Registrar aviso»: el aviso nuevo aparece en «Avisos sin casar» y la fila sale de «Avisos con otro estado» al releer la bandeja. */
export function useRegisterQuarantineNotice() {
  return useApiMutation((v: { noticeId: string } & RegisterNoticeBody) => {
    const { noticeId, ...body } = v;
    return platformPagoPluxApi.registerNotice(noticeId, body);
  }, [pagoPluxInboxKey]);
}
/** «Enviar a revisión»: el pedido sale de «atascados» y entra en «Pedidos en revisión» al releer la bandeja. */
export function useSendIntentToReview() {
  return useApiMutation((v: { intentId: string; note: string }) => platformPagoPluxApi.sendToReview(v.intentId, v.note), [pagoPluxInboxKey]);
}
