import { api } from '@/lib/api/client';
import type { LinkResult, PagoPluxInbox, RegisterNoticeBody, RegisterResult } from './types';

const enc = encodeURIComponent;

/** Cliente de la bandeja de PagoPlux del portal (BFF → `/api/platform/pagoplux/inbox`, solo PLATFORM_ADMIN). */
export const platformPagoPluxApi = {
  inbox: () => api.get<PagoPluxInbox>('platform/pagoplux/inbox'),
  /** Asigna el aviso al pedido y lo liquida. 409: el importe no coincide, el aviso no está pagado o la transacción no se puede asignar. */
  link: (eventId: string, intentId: string) => api.post<LinkResult>(`platform/pagoplux/inbox/events/${enc(eventId)}/link`, { intentId }),
  /** Cierra el aviso sin liquidar nada. La nota es obligatoria (1..500 caracteres, sin caracteres de control). */
  discard: (eventId: string, note: string) => api.post<void>(`platform/pagoplux/inbox/events/${enc(eventId)}/discard`, { note }),
  /** Suelta la transacción de un pedido en revisión: su aviso vuelve a la bandeja sin casar. */
  release: (intentId: string) => api.post<void>(`platform/pagoplux/inbox/intents/${enc(intentId)}/release`),
  /**
   * «Registrar aviso»: convierte una fila de cuarentena `PAGADO` en un aviso abierto y sin casar (no liquida nada). `noticeId` es el `id` de la
   * fila `QUARANTINE`. 422 con `field` (`transactionId`, `amountCents` o `note`); 404 si la fila no existe; 409 si ya se resolvió o no es `PAGADO`.
   */
  registerNotice: (noticeId: string, body: RegisterNoticeBody) =>
    api.post<RegisterResult>(`platform/pagoplux/inbox/quarantine/${enc(noticeId)}/register`, body),
  /**
   * «Descartar» una fila de cuarentena (cualquier estado o motivo): la cierra con una nota sin crear ningún aviso ni tocar pedidos. La nota es
   * obligatoria (1..500 caracteres, sin caracteres de control; 422 con `field = note`). 404 si la fila no existe; 409 si ya se resolvió.
   */
  discardQuarantineNotice: (noticeId: string, note: string) => api.post<void>(`platform/pagoplux/inbox/quarantine/${enc(noticeId)}/discard`, { note }),
  /**
   * «Anular registro»: borra un aviso creado con «Registrar aviso» y devuelve su fila a «Avisos con otro estado» para registrarla de nuevo con
   * los datos correctos. Sin cuerpo. 404 si el aviso ya no existe (otra persona lo anuló); 409 si no se puede anular (ya vinculado o cerrado,
   * un aviso real del webhook o uno sin fila de origen).
   */
  annulRegisteredNotice: (eventId: string) => api.post<void>(`platform/pagoplux/inbox/events/${enc(eventId)}/annul`),
  /**
   * «Enviar a revisión»: un pedido `CLAIMED` atascado pasa a `REVIEW` conservando su transacción. La nota es obligatoria (como la de descartar).
   * 404 si el pedido no existe; 409 si ya no es un reclamado atascado (un `SETTLING` o un `PAID` nunca retroceden).
   */
  sendToReview: (intentId: string, note: string) => api.post<void>(`platform/pagoplux/inbox/intents/${enc(intentId)}/review`, { note }),
};
