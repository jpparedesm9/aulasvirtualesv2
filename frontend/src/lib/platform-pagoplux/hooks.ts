'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformPagoPluxApi } from './api';
import { pagoPluxInboxKey } from './keys';
import type { PagoPluxInbox, RegisterNoticeBody } from './types';

/**
 * File: platform-pagoplux/hooks.ts
 *
 * Hooks de la bandeja de PagoPlux del portal de plataforma: una consulta y las acciones que la modifican. Toda acción que sale bien vuelve
 * a leer la bandeja (`pagoPluxInboxKey`).
 */

/**
 * Constant: STALE
 *
 * Los datos llegan ya cargados por la página de servidor: `staleTime` evita pedirlos otra vez al montar.
 */
const STALE = 30_000;

/**
 * Function: usePagoPluxInbox
 *
 * Bandeja de avisos y pedidos de PagoPlux que requieren trabajo manual (<PagoPluxInbox>).
 */
export function usePagoPluxInbox(initialData?: PagoPluxInbox) {
  return useQuery({ queryKey: pagoPluxInboxKey, queryFn: platformPagoPluxApi.inbox, initialData, staleTime: STALE });
}

/**
 * Function: useLinkInboxEvent
 *
 * Vincula un aviso sin casar a un pedido. Cada acción que sale bien relee la bandeja antes de resolver: el aviso o el pedido tratado ya no
 * aparece.
 */
export function useLinkInboxEvent() {
  return useApiMutation((v: { eventId: string; intentId: string }) => platformPagoPluxApi.link(v.eventId, v.intentId), [pagoPluxInboxKey]);
}
/**
 * Function: useDiscardInboxEvent
 *
 * Descarta un aviso sin casar con una nota.
 */
export function useDiscardInboxEvent() {
  return useApiMutation((v: { eventId: string; note: string }) => platformPagoPluxApi.discard(v.eventId, v.note), [pagoPluxInboxKey]);
}
/**
 * Function: useReleaseInboxIntent
 *
 * Libera un pedido en revisión.
 */
export function useReleaseInboxIntent() {
  return useApiMutation((intentId: string) => platformPagoPluxApi.release(intentId), [pagoPluxInboxKey]);
}
/**
 * Function: useRegisterQuarantineNotice
 *
 * «Registrar aviso»: el aviso nuevo aparece en «Avisos sin casar» y la fila sale de «Avisos con otro estado» al releer la bandeja.
 */
export function useRegisterQuarantineNotice() {
  return useApiMutation((v: { noticeId: string } & RegisterNoticeBody) => {
    const { noticeId, ...body } = v;
    return platformPagoPluxApi.registerNotice(noticeId, body);
  }, [pagoPluxInboxKey]);
}
/** «Descartar» una fila de cuarentena: la fila sale de «Avisos con otro estado» al releer la bandeja. */
export function useDiscardQuarantineNotice() {
  return useApiMutation((v: { noticeId: string; note: string }) => platformPagoPluxApi.discardQuarantineNotice(v.noticeId, v.note), [pagoPluxInboxKey]);
}
/** «Anular registro»: el aviso sale de «Avisos sin casar» y su fila vuelve a «Avisos con otro estado» al releer la bandeja. */
export function useAnnulRegisteredNotice() {
  return useApiMutation((eventId: string) => platformPagoPluxApi.annulRegisteredNotice(eventId), [pagoPluxInboxKey]);
}
/** «Enviar a revisión»: el pedido sale de «atascados» y entra en «Pedidos en revisión» al releer la bandeja. */
export function useSendIntentToReview() {
  return useApiMutation((v: { intentId: string; note: string }) => platformPagoPluxApi.sendToReview(v.intentId, v.note), [pagoPluxInboxKey]);
}
