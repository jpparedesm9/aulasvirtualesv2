import { api } from '@/lib/api/client';
import type { LinkResult, PagoPluxInbox } from './types';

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
};
