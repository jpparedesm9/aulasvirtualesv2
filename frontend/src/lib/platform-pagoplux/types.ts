import type { PaymentPurpose } from '@/lib/pagoplux/types';

/**
 * File: platform-pagoplux/types.ts
 *
 * Types and limits of the PagoPlux inbox of the platform portal (`/api/platform/pagoplux/inbox`).
 */

/**
 * Constant: NOTE_MAX
 *
 * Maximum length of the note of «Descartar» (a notice or a quarantine row), «Registrar aviso» and «Enviar a revisión» (backend `PlatformPagoPluxInboxController.NOTE_MAX`).
 */
export const NOTE_MAX = 500;

/**
 * Constant: TRANSACTION_ID_MAX
 *
 * Maximum length of the `id_transaccion` typed in «Registrar aviso» (backend `TransactionIds.MAX`).
 */
export const TRANSACTION_ID_MAX = 128;

/**
 * Constant: AMOUNT_CENTS_MAX
 *
 * Largest amount «Registrar aviso» accepts, in cents (`Integer.MAX_VALUE`: the backend receives it as a 32-bit integer).
 */
export const AMOUNT_CENTS_MAX = 2_147_483_647;

/**
 * Constant: PAGOPLUX_PAID_STATE
 *
 * State of a payment-made notice (backend `SettlementService.PAID_STATE`): only a notice in this state can be linked to an order.
 */
export const PAGOPLUX_PAID_STATE = 'PAGADO';

/**
 * Interface: InboxEvent
 *
 * Unmatched notice. Contract of `/api/platform/pagoplux/inbox` (backend `PagoPluxInboxDtos`): safe fields only, never the payer's name or identification
 * nor their hashes. `note` is the outcome annotated by the system (a code) or, on a notice created with «Registrar aviso», the person's
 * note with the prefix `REGISTRADO: `. `registered`: the notice was created by a person with «Registrar aviso» and is still open; it can be «Anular
 * registro» (and registered again with the right data) and can no longer be «Descartar» (the backend answers 409).
 */
export interface InboxEvent {
  id: string; transactionId: string; state: string; amountCents: number; cardIssuer: string | null; cardType: string | null; tipoPago: string | null;
  voucher: string | null; paidAt: string | null; receivedAt: string; note: string | null; registered: boolean;
  /** Orders it can be linked with (backend `PaymentIntentStore.inboxCandidates`): same amount, open, without another transaction, up to 20. */
  candidates: InboxCandidate[];
}

/**
 * Interface: InboxCandidate
 *
 * Candidate order for an unmatched notice (`PENDING`, `CLAIMED`, `EXPIRED` or `REVIEW`), without payer data.
 */
export interface InboxCandidate {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  createdAt: string;
}

/**
 * Interface: InboxIntent
 *
 * Order in `REVIEW`. `tenantSlug` is null if the institution no longer exists; `transactionId` is null if it has no transaction to release. `note` is
 * the outcome annotated by the system (a code) or, if a person sent it to review from «atascados», their note with the prefix `REVISIÓN MANUAL: `
 * (free text: it does not reach the payer's browser, only this inbox).
 */
export interface InboxIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string;
}

/**
 * Interface: StuckIntent
 *
 * Stuck order: `CLAIMED` without a notice or `SETTLING` unfinished since `since` (its claim or its creation). `note` is the last annotated error
 * (the exception class), if any. Only a `CLAIMED` one admits an action («Enviar a revisión»); a `SETTLING` one never goes backwards.
 */
export interface StuckIntent {
  id: string; tenantId: string; tenantSlug: string | null; purpose: PaymentPurpose; purposeRef: string | null; amountCents: number; status: string;
  transactionId: string | null; note: string | null; createdAt: string; since: string;
}

/**
 * Type: QuarantineReason
 *
 * Reason (fixed code) why an authenticated but unreadable notice went to quarantine (backend `PagoPluxEventStore.Reason`). `UNKNOWN` is
 * read-only: the backend returns it when the table stores a reason it no longer recognizes, so the row stays visible instead of breaking the list.
 */
export type QuarantineReason = 'EMPTY_BODY' | 'BODY_TOO_LARGE' | 'NOT_JSON' | 'NOT_AN_OBJECT' | 'INVALID_FIELDS' | 'UNKNOWN';

/**
 * Interface: OtherStateNotice
 *
 * Row of «Avisos con otro estado»: a stored notice with a state other than `PAGADO` (`EVENT`, only from the last 14 days) or an authenticated
 * unreadable notice in quarantine (`QUARANTINE`, of any date: it is the only trace of a notice that was not applied). The backend trims
 * the set to the 100 most recent and pins the quarantined `PAGADO` ones on top. A quarantine row may arrive without `transactionId`,
 * `state` or `amountCents` (they could not be read) and carries `reason` and `failingFields` (field names); a stored notice carries
 * `intentStatus`, the status of the order it matched (null if it did not match). `intentPaid`: that order is already `PAID` or `SETTLING`, money was
 * received and the processor then reported another state. Never payer data. Actions: every `QUARANTINE` row, whatever its state or
 * reason, can be «Descartar» with a note (it closes the row without creating a notice); only one with `state = PAGADO` also admits «Registrar
 * aviso». A stored notice (`EVENT`) has no action here.
 */
export interface OtherStateNotice {
  kind: 'EVENT' | 'QUARANTINE'; id: string; receivedAt: string; transactionId: string | null; state: string | null; amountCents: number | null;
  reason: QuarantineReason | null; failingFields: string[] | null; intentStatus: string | null; intentPaid: boolean;
}

/**
 * Interface: PagoPluxInbox
 *
 * Each list arrives bounded to 100 rows: it is a work queue, not a history. The actions per list: link an unmatched notice and
 * discard it (or cancel its registration if «Registrar aviso» created it), release an order under review, send a stuck `CLAIMED` order
 * to review, and discard or register (if `PAGADO`) a quarantine row.
 */
export interface PagoPluxInbox { events: InboxEvent[]; intents: InboxIntent[]; stuck: StuckIntent[]; otherStates: OtherStateNotice[] }

/**
 * Interface: LinkResult
 *
 * Status the order ended up in after linking the notice (`PAID` if it was settled).
 */
export interface LinkResult { intentId: string; eventId: string; status: string }

/**
 * Interface: RegisterResult
 *
 * Result of «Registrar aviso»: `eventId` is the notice opened in «Avisos sin casar». `created = false` if that transaction already had a
 * `PAGADO` notice: it is not duplicated, and the quarantine row is resolved anyway (the `eventId` is that of the notice that already existed).
 */
export interface RegisterResult { eventId: string; created: boolean }

/**
 * Interface: RegisterNoticeBody
 *
 * What the person types in «Registrar aviso» (backend `RegisterBody`): the amount goes in whole cents, never in dollars.
 */
export interface RegisterNoticeBody { transactionId: string; amountCents: number; note: string }
