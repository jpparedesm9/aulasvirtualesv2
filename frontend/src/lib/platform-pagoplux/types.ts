import type { PaymentPurpose } from '@/lib/pagoplux/types';

/** Largo máximo de la nota de «Descartar» (backend `PlatformPagoPluxInboxController.NOTE_MAX`). */
export const NOTE_MAX = 500;

/** Estado de un aviso de pago hecho (backend `SettlementService.PAID_STATE`): solo un aviso en este estado se puede vincular a un pedido. */
export const PAGOPLUX_PAID_STATE = 'PAGADO';

/**
 * Contrato de `/api/platform/pagoplux/inbox` (backend `PagoPluxInboxDtos`): solo campos seguros, nunca el nombre ni la identificación del
 * pagador ni sus hashes. `note` es el desenlace anotado por el sistema (un código), no texto de una persona.
 */
export interface InboxEvent {
  id: string; transactionId: string; state: string; amountCents: number; cardIssuer: string | null; cardType: string | null; tipoPago: string | null;
  voucher: string | null; paidAt: string | null; receivedAt: string; note: string | null;
}

/** Pedido en `REVIEW`. `tenantSlug` es nulo si la institución ya no existe; `transactionId` es nulo si no tiene transacción que liberar. */
export interface InboxIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string;
}

/** Cada lista llega acotada a 100 filas: es una cola de trabajo, no un historial. */
export interface PagoPluxInbox { events: InboxEvent[]; intents: InboxIntent[] }

/** Estado en que quedó el pedido tras vincular el aviso (`PAID` si se liquidó). */
export interface LinkResult { intentId: string; eventId: string; status: string }
