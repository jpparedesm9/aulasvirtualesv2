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
  /** Pedidos con que se puede vincular (backend `PaymentIntentStore.inboxCandidates`): mismo importe, abiertos, sin otra transacción, hasta 20. */
  candidates: InboxCandidate[];
}

/** Pedido candidato de un aviso sin casar (`PENDING`, `CLAIMED`, `EXPIRED` o `REVIEW`), sin datos del pagador. */
export interface InboxCandidate {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  createdAt: string;
}

/** Pedido en `REVIEW`. `tenantSlug` es nulo si la institución ya no existe; `transactionId` es nulo si no tiene transacción que liberar. */
export interface InboxIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string;
}

/**
 * Pedido atascado (solo lectura): `CLAIMED` sin aviso o `SETTLING` sin terminar desde `since` (su reclamo o su creación). `note` es el último
 * error anotado (la clase de la excepción), si lo hay.
 */
export interface StuckIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string; since: string;
}

/** Motivo (código fijo) por el que un aviso autenticado pero ilegible fue a cuarentena (backend `PagoPluxEventStore.Reason`). */
export type QuarantineReason = 'EMPTY_BODY' | 'BODY_TOO_LARGE' | 'NOT_JSON' | 'NOT_AN_OBJECT' | 'INVALID_FIELDS';

/**
 * Fila de «Avisos con otro estado» (solo lectura): un aviso guardado con estado distinto de `PAGADO` (`EVENT`, solo de los últimos 14 días)
 * o un aviso autenticado e ilegible en cuarentena (`QUARANTINE`, de cualquier fecha: no se puede descartar y es el único rastro de un aviso
 * que no se aplicó; el backend recorta el conjunto a las 100 más recientes). Una fila de cuarentena puede llegar sin `transactionId`, `state` ni
 * `amountCents` (no se pudieron leer) y lleva `reason` y `failingFields` (nombres de campo); un aviso guardado lleva `intentStatus`, el estado
 * del pedido con que se casó (nulo si no se casó). `intentPaid`: ese pedido ya está `PAID` o `SETTLING`, hay dinero recibido y el procesador
 * avisó otro estado después. Nunca datos del pagador.
 */
export interface OtherStateNotice {
  kind: 'EVENT' | 'QUARANTINE'; id: string; receivedAt: string; transactionId: string | null; state: string | null; amountCents: number | null;
  reason: QuarantineReason | null; failingFields: string[] | null; intentStatus: string | null; intentPaid: boolean;
}

/** Cada lista llega acotada a 100 filas: es una cola de trabajo, no un historial. */
export interface PagoPluxInbox { events: InboxEvent[]; intents: InboxIntent[]; stuck: StuckIntent[]; otherStates: OtherStateNotice[] }

/** Estado en que quedó el pedido tras vincular el aviso (`PAID` si se liquidó). */
export interface LinkResult { intentId: string; eventId: string; status: string }
