/**
 * File: membership/types.ts
 *
 * Espejo de los DTO de membresías del backend (`membership`): `MembershipDtos`, `MembershipJoinService.PublicView` y
 * `MembershipOfferService.OfferView`. Instantes ISO-8601.
 */

/**
 * Type: MemberStatus
 *
 * Estado de la suscripción de un miembro.
 */
export type MemberStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
/**
 * Type: MemberSource
 *
 * Origen de la membresía. `PAGOPLUX`: membresía prepago de un mes (se paga de nuevo con «Renovar»); no se renueva sola como la de PayPal.
 */
export type MemberSource = 'PAYPAL' | 'FREE' | 'MANUAL' | 'PAGOPLUX';
/**
 * Type: JoinProvider
 *
 * Medio de pago de un alta (`JoinRequest.provider` del backend). Sin él decide el servidor: PayPal si está configurado, si no PagoPlux si está activo.
 */
export type JoinProvider = 'PAYPAL' | 'PAGOPLUX';
export interface PublicCourse { id: string; fullName: string; summary: string | null }
/**
 * Interface: PublicMembership
 *
 * Oferta pública de la membresía. `pagoPluxEnabled`: PagoPlux activo en la plataforma; `paypalConfigured`: PayPal configurado. Con ambos, la página de alta ofrece solo los
 * medios que hay. `pagoPluxTaxIncluded`: modo de impuesto `BASE12` de PagoPlux (el resumen de `/pagar` dice «IVA incluido»).
 */
export interface PublicMembership { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; courses: PublicCourse[]; pagoPluxEnabled: boolean; paypalConfigured: boolean; pagoPluxTaxIncluded: boolean }
export interface JoinBody { displayName: string; email: string; password: string; locale: string; provider?: JoinProvider }
/**
 * Interface: JoinResponse
 *
 * Respuesta del alta. `approvalUrl`: aprobación de PayPal (https); `payUrl`: ruta relativa a `/pagar` de PagoPlux. Nulos los dos en un alta gratuita; una alta retomada puede traer solo `payUrl` aunque se eligiera PayPal.
 */
export interface JoinResponse { subscriptionId: string; approvalUrl: string | null; confirmationSent: boolean; payUrl: string | null }
/**
 * Interface: RenewResponse
 *
 * «Renovar» (prepago con PagoPlux): la fila que se paga y la ruta relativa a `/pagar`.
 */
export interface RenewResponse { subscriptionId: string; payUrl: string }
/**
 * Interface: ReturnResponse
 *
 * Estado al volver del pago. `source`: fuente de la fila que se consultó (decide la redacción de la página de retorno: PayPal o neutra).
 */
export interface ReturnResponse { status: MemberStatus; accountReady: boolean; source: MemberSource }
/** Quién pidió la baja (`CancelOrigin` del backend). */
export type CancelOrigin = 'SELF' | 'ADMIN' | 'USER_SUSPENDED' | 'TENANT_SUSPENDED' | 'PAYPAL' | 'PLATFORM';
/** Motivos de la lista que ofrece «Cancelar suscripción» (opcionales). */
export type CancelReasonCode = 'PRICE' | 'NOT_USING' | 'CONTENT' | 'TECHNICAL' | 'OTHER';
export interface CancelBody { reasonCode?: CancelReasonCode; reasonText?: string }
/**
 * Interface: SuccessorView
 *
 * Sucesora aprobada de «mantener»: `firstChargeAt` es el día de su primer cobro (el fin de lo ya pagado).
 */
export interface SuccessorView { status: MemberStatus; priceCents: number; firstChargeAt: string | null }
/**
 * Interface: MemberView
 *
 * Vista del miembro. Los datos de la baja son nulos si no la pidió; el miembro nunca sabe si PayPal ya la confirmó. `keepAvailable`: puede mantener la cancelada ahora,
 * con `keepPriceCents` (el precio de la oferta de hoy).
 */
export interface MemberView {
  id: string; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean;
  cancelRequestedAt: string | null; cancelOrigin: CancelOrigin | null; cancelReasonCode: string | null; cancelReasonText: string | null;
  keepAvailable: boolean; keepPriceCents: number | null; successor: SuccessorView | null;
}
export interface KeepResponse { approveUrl: string }
export interface MyMembership { offer: PublicMembership; subscription: MemberView | null }
export interface OfferView { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; sellingEnabled: boolean; paypalConfigured: boolean; estimatedNetCents: number; pagoPluxEnabled: boolean }
export interface OfferUpdate { enabled: boolean; priceCents: number; title: string | null; benefits: string | null }
/**
 * Interface: MonthIncome
 *
 * Un mes de ingresos (reembolsos, tarifas y comisión en positivo; `commissionCents` ya descuenta la comisión devuelta; `netCents` = bruto − reembolsos − tarifas − comisión). La serie es NETA POR MES DE LA VENTA: un reembolso o reversión se asienta en el mes del cobro que revierte (no en el
 * mes en que ocurre), así que un mes pasado puede bajar con el tiempo y la suma de la serie NO es el movimiento del saldo.
 */
export interface MonthIncome { month: string; grossCents: number; refundsCents: number; feesCents: number; commissionCents: number; netCents: number }
/**
 * Interface: IncomeView
 *
 * `availableCents` puede ser negativo (reembolsos o disputas por encima de lo cobrado); `pendingCents` está en retención `holdDays` días.
 */
export interface IncomeView { availableCents: number; pendingCents: number; months: MonthIncome[]; activeMembers: number; mrrCents: number; holdDays: number }
/**
 * Interface: MemberRow
 *
 * Fila de la lista de miembros; `cancelPending`: baja pedida y aún sin confirmar en PayPal.
 */
export interface MemberRow {
  subscriptionId: string; userId: string; displayName: string | null; email: string | null; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null;
  cancelAtPeriodEnd: boolean; createdAt: string; cancelRequestedAt: string | null; cancelOrigin: CancelOrigin | null; cancelReasonCode: string | null; cancelReasonText: string | null; cancelPending: boolean;
}
export type RefundBlocked = 'NO_PAYMENT' | 'PERIOD_ENDED' | 'ALREADY_REFUNDED' | 'INSUFFICIENT_BALANCE';
/**
 * Interface: CancelPreview
 *
 * Vista previa de cancelar el cobro de un miembro: `refundDebitCents` es lo que el reembolso descuenta a la institución.
 */
export interface CancelPreview { cancellable: boolean; periodEnd: string | null; refundable: boolean; refundDebitCents: number | null; refundBlocked: RefundBlocked | null }
export interface MemberCancelBody { refundLastPayment: boolean; note: string | null }
export interface MemberCancelResponse { member: MemberRow; refund: 'NONE' | 'DONE' | 'FAILED' }
export interface MembershipPaymentRow { id: string; memberName: string | null; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null; feeCents: number; commissionCents: number; netCents: number }
