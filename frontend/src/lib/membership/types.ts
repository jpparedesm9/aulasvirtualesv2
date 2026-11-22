/**
 * File: membership/types.ts
 *
 * Mirror of the backend membership DTOs (`membership`): `MembershipDtos`, `MembershipJoinService.PublicView` and
 * `MembershipOfferService.OfferView`. ISO-8601 instants.
 */

/**
 * Type: MemberStatus
 *
 * Status of a member's subscription.
 */
export type MemberStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
/**
 * Type: MemberSource
 *
 * Origin of the membership. `PAGOPLUX`: one-month prepaid membership (paid again with «Renovar»); it does not renew on its own like PayPal's.
 */
export type MemberSource = 'PAYPAL' | 'FREE' | 'MANUAL' | 'PAGOPLUX';
/**
 * Type: JoinProvider
 *
 * Payment method of a sign-up (backend `JoinRequest.provider`). Without it the server decides: PayPal if configured, otherwise PagoPlux if active.
 */
export type JoinProvider = 'PAYPAL' | 'PAGOPLUX';
export interface PublicCourse { id: string; fullName: string; summary: string | null }
/**
 * Interface: PublicMembership
 *
 * Public membership offer. `pagoPluxEnabled`: PagoPlux active on the platform; `paypalConfigured`: PayPal configured. With both, the sign-up page offers only the
 * methods that exist. `pagoPluxTaxIncluded`: PagoPlux `BASE12` tax mode (the `/pagar` summary says «IVA incluido»).
 */
export interface PublicMembership { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; courses: PublicCourse[]; pagoPluxEnabled: boolean; paypalConfigured: boolean; pagoPluxTaxIncluded: boolean }
export interface JoinBody { displayName: string; email: string; password: string; locale: string; provider?: JoinProvider }
/**
 * Interface: JoinResponse
 *
 * Sign-up response. `approvalUrl`: PayPal approval (https); `payUrl`: relative route to PagoPlux's `/pagar`. Both null on a free sign-up; a resumed sign-up may carry only `payUrl` even if PayPal was chosen.
 */
export interface JoinResponse { subscriptionId: string; approvalUrl: string | null; confirmationSent: boolean; payUrl: string | null }
/**
 * Interface: RenewResponse
 *
 * «Renovar» (PagoPlux prepaid): the row being paid and the relative route to `/pagar`.
 */
export interface RenewResponse { subscriptionId: string; payUrl: string }
/**
 * Interface: ReturnResponse
 *
 * Status on returning from payment. `source`: source of the row that was queried (decides the wording of the return page: PayPal or neutral).
 */
export interface ReturnResponse { status: MemberStatus; accountReady: boolean; source: MemberSource }
/** Who requested the cancellation (backend `CancelOrigin`). */
export type CancelOrigin = 'SELF' | 'ADMIN' | 'USER_SUSPENDED' | 'TENANT_SUSPENDED' | 'PAYPAL' | 'PLATFORM';
/** Reasons in the list offered by «Cancelar suscripción» (optional). */
export type CancelReasonCode = 'PRICE' | 'NOT_USING' | 'CONTENT' | 'TECHNICAL' | 'OTHER';
export interface CancelBody { reasonCode?: CancelReasonCode; reasonText?: string }
/**
 * Interface: SuccessorView
 *
 * Approved successor of «mantener»: `firstChargeAt` is the day of its first charge (the end of what is already paid).
 */
export interface SuccessorView { status: MemberStatus; priceCents: number; firstChargeAt: string | null }
/**
 * Interface: MemberView
 *
 * Member's view. The cancellation data are null if they did not request it; the member never knows whether PayPal already confirmed it. `keepAvailable`: they can keep the cancelled one now,
 * with `keepPriceCents` (today's offer price).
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
 * One month of income (refunds, fees and commission positive; `commissionCents` already discounts the returned commission; `netCents` = gross − refunds − fees − commission). The series is NET BY MONTH OF THE SALE: a refund or reversal is booked in the month of the charge it reverses (not in the
 * month it happens), so a past month may go down over time and the sum of the series is NOT the balance movement.
 */
export interface MonthIncome { month: string; grossCents: number; refundsCents: number; feesCents: number; commissionCents: number; netCents: number }
/**
 * Interface: IncomeView
 *
 * `availableCents` may be negative (refunds or disputes above what was collected); `pendingCents` is held for `holdDays` days.
 */
export interface IncomeView { availableCents: number; pendingCents: number; months: MonthIncome[]; activeMembers: number; mrrCents: number; holdDays: number }
/**
 * Interface: MemberRow
 *
 * Row of the member list; `cancelPending`: cancellation requested and not yet confirmed in PayPal.
 */
export interface MemberRow {
  subscriptionId: string; userId: string; displayName: string | null; email: string | null; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null;
  cancelAtPeriodEnd: boolean; createdAt: string; cancelRequestedAt: string | null; cancelOrigin: CancelOrigin | null; cancelReasonCode: string | null; cancelReasonText: string | null; cancelPending: boolean;
}
export type RefundBlocked = 'NO_PAYMENT' | 'PERIOD_ENDED' | 'ALREADY_REFUNDED' | 'INSUFFICIENT_BALANCE';
/**
 * Interface: CancelPreview
 *
 * Preview of cancelling a member's charge: `refundDebitCents` is what the refund deducts from the institution.
 */
export interface CancelPreview { cancellable: boolean; periodEnd: string | null; refundable: boolean; refundDebitCents: number | null; refundBlocked: RefundBlocked | null }
export interface MemberCancelBody { refundLastPayment: boolean; note: string | null }
export interface MemberCancelResponse { member: MemberRow; refund: 'NONE' | 'DONE' | 'FAILED' }
export interface MembershipPaymentRow { id: string; memberName: string | null; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null; feeCents: number; commissionCents: number; netCents: number }
