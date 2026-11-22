'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { platformPagoPluxApi } from './api';
import { pagoPluxInboxKey } from './keys';
import type { PagoPluxInbox, RegisterNoticeBody } from './types';

/**
 * File: platform-pagoplux/hooks.ts
 *
 * Hooks of the PagoPlux inbox of the platform portal: a query and the actions that modify it. Every action that succeeds re-reads
 * the inbox (`pagoPluxInboxKey`).
 */

/**
 * Constant: STALE
 *
 * The data arrives already loaded by the server page: `staleTime` avoids requesting it again on mount.
 */
const STALE = 30_000;

/**
 * Function: usePagoPluxInbox
 *
 * Inbox of PagoPlux notices and orders that require manual work (<PagoPluxInbox>).
 */
export function usePagoPluxInbox(initialData?: PagoPluxInbox) {
  return useQuery({ queryKey: pagoPluxInboxKey, queryFn: platformPagoPluxApi.inbox, initialData, staleTime: STALE });
}

/**
 * Function: useLinkInboxEvent
 *
 * Links an unmatched notice to an order. Every action that succeeds re-reads the inbox before resolving: the handled notice or order no
 * longer appears.
 */
export function useLinkInboxEvent() {
  return useApiMutation((v: { eventId: string; intentId: string }) => platformPagoPluxApi.link(v.eventId, v.intentId), [pagoPluxInboxKey]);
}
/**
 * Function: useDiscardInboxEvent
 *
 * Discards an unmatched notice with a note.
 */
export function useDiscardInboxEvent() {
  return useApiMutation((v: { eventId: string; note: string }) => platformPagoPluxApi.discard(v.eventId, v.note), [pagoPluxInboxKey]);
}
/**
 * Function: useReleaseInboxIntent
 *
 * Releases an order under review.
 */
export function useReleaseInboxIntent() {
  return useApiMutation((intentId: string) => platformPagoPluxApi.release(intentId), [pagoPluxInboxKey]);
}
/**
 * Function: useRegisterQuarantineNotice
 *
 * «Registrar aviso»: the new notice appears in «Avisos sin casar» and the row leaves «Avisos con otro estado» when the inbox is re-read.
 */
export function useRegisterQuarantineNotice() {
  return useApiMutation((v: { noticeId: string } & RegisterNoticeBody) => {
    const { noticeId, ...body } = v;
    return platformPagoPluxApi.registerNotice(noticeId, body);
  }, [pagoPluxInboxKey]);
}
/** «Descartar» a quarantine row: the row leaves «Avisos con otro estado» when the inbox is re-read. */
export function useDiscardQuarantineNotice() {
  return useApiMutation((v: { noticeId: string; note: string }) => platformPagoPluxApi.discardQuarantineNotice(v.noticeId, v.note), [pagoPluxInboxKey]);
}
/** «Anular registro»: the notice leaves «Avisos sin casar» and its row returns to «Avisos con otro estado» when the inbox is re-read. */
export function useAnnulRegisteredNotice() {
  return useApiMutation((eventId: string) => platformPagoPluxApi.annulRegisteredNotice(eventId), [pagoPluxInboxKey]);
}
/** «Enviar a revisión»: the order leaves «atascados» and enters «Pedidos en revisión» when the inbox is re-read. */
export function useSendIntentToReview() {
  return useApiMutation((v: { intentId: string; note: string }) => platformPagoPluxApi.sendToReview(v.intentId, v.note), [pagoPluxInboxKey]);
}
