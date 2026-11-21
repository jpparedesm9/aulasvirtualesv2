/** Contrato de `/api/{tenant,public}/pagoplux/*` (backend `PagoPluxDtos`, `IntentService`). */
export type PaymentPurpose = 'PLAN' | 'PACK' | 'MEMBERSHIP';
export const PAYMENT_PURPOSES: readonly PaymentPurpose[] = ['PLAN', 'PACK', 'MEMBERSHIP'];

export type IntentStatus = 'PENDING' | 'CLAIMED' | 'SETTLING' | 'PAID' | 'REVIEW' | 'EXPIRED';

/** Datos de facturación del pagador: viajan al backend y al Paybox; no se guardan (ni en el servidor ni en el navegador). */
export interface Payer { identification: string; name: string; phone: string; address: string; email: string }

export interface IntentBody { purpose: PaymentPurpose; ref: string; payer: Payer }

/** Objeto de datos del Paybox tal como lo arma el backend (`PayboxDataBuilder`), SIN callbacks: la página añade `onAuthorize`. */
export type PayboxData = Record<string, unknown>;

export interface PayboxScripts { jquery: string; paybox: string }

export interface IntentCreated { intentId: string; data: PayboxData; scripts: PayboxScripts; environment: string }

export interface IntentStatusView { id: string; status: IntentStatus; purpose: PaymentPurpose }

export interface ClaimBody { intentId: string; transactionId: string }

/**
 * Lo que el Paybox entrega a `onAuthorize`. Viene del navegador: NUNCA prueba un pago; solo aporta el `id_transaccion` a reclamar, que en
 * un cobro aprobado va dentro de `detail` (`{ status: 'succeeded', detail: { id_transaccion, … } }`).
 */
export interface PayboxResponse { status?: unknown; detail?: unknown; id_transaccion?: unknown; [key: string]: unknown }

/** Global `Data` que expone el script del Paybox. */
export interface PayboxGlobal {
  init(data: PayboxData & { onAuthorize(response: PayboxResponse): void }): void;
  reload(data: PayboxData): void;
}

declare global {
  interface Window { Data?: PayboxGlobal }
}
