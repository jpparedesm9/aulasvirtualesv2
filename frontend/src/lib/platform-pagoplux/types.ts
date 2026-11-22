import type { PaymentPurpose } from '@/lib/pagoplux/types';

/**
 * File: platform-pagoplux/types.ts
 *
 * Tipos y límites de la bandeja de PagoPlux del portal de plataforma (`/api/platform/pagoplux/inbox`).
 */

/**
 * Constant: NOTE_MAX
 *
 * Largo máximo de la nota de «Descartar» (un aviso o una fila de cuarentena), «Registrar aviso» y «Enviar a revisión» (backend `PlatformPagoPluxInboxController.NOTE_MAX`).
 */
export const NOTE_MAX = 500;

/**
 * Constant: TRANSACTION_ID_MAX
 *
 * Largo máximo del `id_transaccion` que se teclea en «Registrar aviso» (backend `TransactionIds.MAX`).
 */
export const TRANSACTION_ID_MAX = 128;

/**
 * Constant: AMOUNT_CENTS_MAX
 *
 * Mayor importe que acepta «Registrar aviso», en centavos (`Integer.MAX_VALUE`: el backend lo recibe como un entero de 32 bits).
 */
export const AMOUNT_CENTS_MAX = 2_147_483_647;

/**
 * Constant: PAGOPLUX_PAID_STATE
 *
 * Estado de un aviso de pago hecho (backend `SettlementService.PAID_STATE`): solo un aviso en este estado se puede vincular a un pedido.
 */
export const PAGOPLUX_PAID_STATE = 'PAGADO';

/**
 * Interface: InboxEvent
 *
 * Aviso sin casar. Contrato de `/api/platform/pagoplux/inbox` (backend `PagoPluxInboxDtos`): solo campos seguros, nunca el nombre ni la identificación del
 * pagador ni sus hashes. `note` es el desenlace anotado por el sistema (un código) o, en un aviso creado con «Registrar aviso», la nota de la
 * persona con el prefijo `REGISTRADO: `. `registered`: el aviso lo creó una persona con «Registrar aviso» y sigue abierto; se puede «Anular
 * registro» (y volver a registrarlo con los datos correctos) y ya no se puede «Descartar» (el backend responde 409).
 */
export interface InboxEvent {
  id: string; transactionId: string; state: string; amountCents: number; cardIssuer: string | null; cardType: string | null; tipoPago: string | null;
  voucher: string | null; paidAt: string | null; receivedAt: string; note: string | null; registered: boolean;
  /** Pedidos con que se puede vincular (backend `PaymentIntentStore.inboxCandidates`): mismo importe, abiertos, sin otra transacción, hasta 20. */
  candidates: InboxCandidate[];
}

/**
 * Interface: InboxCandidate
 *
 * Pedido candidato de un aviso sin casar (`PENDING`, `CLAIMED`, `EXPIRED` o `REVIEW`), sin datos del pagador.
 */
export interface InboxCandidate {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  createdAt: string;
}

/**
 * Interface: InboxIntent
 *
 * Pedido en `REVIEW`. `tenantSlug` es nulo si la institución ya no existe; `transactionId` es nulo si no tiene transacción que liberar. `note` es
 * el desenlace anotado por el sistema (un código) o, si una persona lo mandó a revisión desde «atascados», su nota con el prefijo `REVISIÓN MANUAL: `
 * (texto libre: no llega al navegador del pagador, solo a esta bandeja).
 */
export interface InboxIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string;
}

/**
 * Interface: StuckIntent
 *
 * Pedido atascado: `CLAIMED` sin aviso o `SETTLING` sin terminar desde `since` (su reclamo o su creación). `note` es el último error anotado
 * (la clase de la excepción), si lo hay. Solo uno `CLAIMED` admite acción («Enviar a revisión»); uno `SETTLING` nunca retrocede.
 */
export interface StuckIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string; since: string;
}

/**
 * Type: QuarantineReason
 *
 * Motivo (código fijo) por el que un aviso autenticado pero ilegible fue a cuarentena (backend `PagoPluxEventStore.Reason`). `UNKNOWN` es solo de
 * lectura: el backend lo devuelve cuando la tabla guarda un motivo que ya no reconoce, para que la fila siga viéndose en vez de romper la lista.
 */
export type QuarantineReason = 'EMPTY_BODY' | 'BODY_TOO_LARGE' | 'NOT_JSON' | 'NOT_AN_OBJECT' | 'INVALID_FIELDS' | 'UNKNOWN';

/**
 * Interface: OtherStateNotice
 *
 * Fila de «Avisos con otro estado»: un aviso guardado con estado distinto de `PAGADO` (`EVENT`, solo de los últimos 14 días) o un aviso
 * autenticado e ilegible en cuarentena (`QUARANTINE`, de cualquier fecha: es el único rastro de un aviso que no se aplicó). El backend recorta
 * el conjunto a las 100 más recientes y fija arriba las `PAGADO` de cuarentena. Una fila de cuarentena puede llegar sin `transactionId`,
 * `state` ni `amountCents` (no se pudieron leer) y lleva `reason` y `failingFields` (nombres de campo); un aviso guardado lleva
 * `intentStatus`, el estado del pedido con que se casó (nulo si no se casó). `intentPaid`: ese pedido ya está `PAID` o `SETTLING`, hay dinero
 * recibido y el procesador avisó otro estado después. Nunca datos del pagador. Acciones: toda fila `QUARANTINE`, sea cual sea su estado o su
 * motivo, se puede «Descartar» con una nota (cierra la fila sin crear un aviso); solo la que tiene `state = PAGADO` admite además «Registrar
 * aviso». Un aviso guardado (`EVENT`) no tiene acción aquí.
 */
export interface OtherStateNotice {
  kind: 'EVENT' | 'QUARANTINE'; id: string; receivedAt: string; transactionId: string | null; state: string | null; amountCents: number | null;
  reason: QuarantineReason | null; failingFields: string[] | null; intentStatus: string | null; intentPaid: boolean;
}

/**
 * Interface: PagoPluxInbox
 *
 * Cada lista llega acotada a 100 filas: es una cola de trabajo, no un historial. Las acciones por lista: vincular un aviso sin casar y
 * descartarlo (o anular su registro si lo creó «Registrar aviso»), liberar un pedido en revisión, enviar a revisión un pedido `CLAIMED`
 * atascado, y descartar o registrar (si es `PAGADO`) una fila de cuarentena.
 */
export interface PagoPluxInbox { events: InboxEvent[]; intents: InboxIntent[]; stuck: StuckIntent[]; otherStates: OtherStateNotice[] }

/**
 * Interface: LinkResult
 *
 * Estado en que quedó el pedido tras vincular el aviso (`PAID` si se liquidó).
 */
export interface LinkResult { intentId: string; eventId: string; status: string }

/**
 * Interface: RegisterResult
 *
 * Resultado de «Registrar aviso»: `eventId` es el aviso abierto en «Avisos sin casar». `created = false` si esa transacción ya tenía un aviso
 * `PAGADO`: no se duplica, y la fila de cuarentena se resuelve igualmente (el `eventId` es el del aviso que ya existía).
 */
export interface RegisterResult { eventId: string; created: boolean }

/**
 * Interface: RegisterNoticeBody
 *
 * Lo que teclea la persona en «Registrar aviso» (backend `RegisterBody`): el importe va en centavos enteros, nunca en dólares.
 */
export interface RegisterNoticeBody { transactionId: string; amountCents: number; note: string }
