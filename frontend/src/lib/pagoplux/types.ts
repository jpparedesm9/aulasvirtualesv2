/**
 * File: pagoplux/types.ts
 *
 * Contract of `/api/{tenant,public}/pagoplux/*` (backend `PagoPluxDtos`, `IntentService`) and the Paybox's `Data` global.
 */

/**
 * Type: PaymentPurpose
 *
 * What is being paid: a plan, a credit package or a membership.
 */
export type PaymentPurpose = 'PLAN' | 'PACK' | 'MEMBERSHIP';
export const PAYMENT_PURPOSES: readonly PaymentPurpose[] = ['PLAN', 'PACK', 'MEMBERSHIP'];

/**
 * Type: IntentStatus
 *
 * Status of the payment order on the server. The final ones the page recognizes are PAID, REVIEW and EXPIRED (see <usePagoPluxCheckout>).
 */
export type IntentStatus = 'PENDING' | 'CLAIMED' | 'SETTLING' | 'PAID' | 'REVIEW' | 'EXPIRED';

/**
 * Interface: Payer
 *
 * Billing data of the payer: it travels to the backend and the Paybox; it is not stored (neither on the server nor in the browser).
 */
export interface Payer { identification: string; name: string; phone: string; address: string; email: string }

export interface IntentBody { purpose: PaymentPurpose; ref: string; payer: Payer }

/**
 * Type: PayboxData
 *
 * Paybox data object as the backend builds it (`PayboxDataBuilder`), WITHOUT callbacks: the page adds `onAuthorize`.
 */
export type PayboxData = Record<string, unknown>;

export interface PayboxScripts { jquery: string; paybox: string }

export interface IntentCreated { intentId: string; data: PayboxData; scripts: PayboxScripts; environment: string }

export interface IntentStatusView { id: string; status: IntentStatus; purpose: PaymentPurpose }

export interface ClaimBody { intentId: string; transactionId: string }

/**
 * Interface: PayboxResponse
 *
 * What the Paybox delivers to `onAuthorize`. It comes from the browser: it NEVER proves a payment; it only provides the `id_transaccion` to claim, which in
 * an approved charge goes inside `detail` (`{ status: 'succeeded', detail: { id_transaccion, … } }`).
 */
export interface PayboxResponse { status?: unknown; detail?: unknown; id_transaccion?: unknown; [key: string]: unknown }

/**
 * Interface: PayboxGlobal
 *
 * `Data` global exposed by the Paybox script: `init` the first time and `reload` when the order changes.
 */
export interface PayboxGlobal {
  init(data: PayboxData & { onAuthorize(response: PayboxResponse): void }): void;
  reload(data: PayboxData): void;
}

declare global {
  interface Window { Data?: PayboxGlobal }
}
