/** Espejo de los DTO de membresías del backend (`membership`): `MembershipDtos`, `MembershipJoinService.PublicView` y `MembershipOfferService.OfferView`. Instantes ISO-8601. */
export type MemberStatus = 'PENDING' | 'ACTIVE' | 'PAST_DUE' | 'CANCELLED' | 'EXPIRED';
export type MemberSource = 'PAYPAL' | 'FREE' | 'MANUAL';
export interface PublicCourse { id: string; fullName: string; summary: string | null }
export interface PublicMembership { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; courses: PublicCourse[] }
export interface JoinBody { displayName: string; email: string; password: string; locale: string }
export interface JoinResponse { subscriptionId: string; approvalUrl: string | null; confirmationSent: boolean }
export interface ReturnResponse { status: MemberStatus; accountReady: boolean }
export interface MemberView { id: string; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean }
export interface MyMembership { offer: PublicMembership; subscription: MemberView | null }
export interface OfferView { enabled: boolean; priceCents: number; title: string | null; benefits: string | null; sellingEnabled: boolean; paypalConfigured: boolean; estimatedNetCents: number }
export interface OfferUpdate { enabled: boolean; priceCents: number; title: string | null; benefits: string | null }
/**
 * Un mes de ingresos (reembolsos, tarifas y comisión en positivo; `commissionCents` ya descuenta la comisión devuelta; `netCents` = bruto − reembolsos − tarifas − comisión). La serie es NETA POR MES DE LA VENTA: un reembolso o reversión se asienta en el mes del cobro que revierte (no en el
 * mes en que ocurre), así que un mes pasado puede bajar con el tiempo y la suma de la serie NO es el movimiento del saldo.
 */
export interface MonthIncome { month: string; grossCents: number; refundsCents: number; feesCents: number; commissionCents: number; netCents: number }
/** `availableCents` puede ser negativo (reembolsos o disputas por encima de lo cobrado); `pendingCents` está en retención `holdDays` días. */
export interface IncomeView { availableCents: number; pendingCents: number; months: MonthIncome[]; activeMembers: number; mrrCents: number; holdDays: number }
export interface MemberRow { subscriptionId: string; userId: string; displayName: string | null; email: string | null; status: MemberStatus; source: MemberSource; priceCents: number; currentPeriodEnd: string | null; cancelAtPeriodEnd: boolean; createdAt: string }
export interface MembershipPaymentRow { id: string; memberName: string | null; amountCents: number; status: 'COMPLETED' | 'REFUNDED'; paidAt: string; refundedAt: string | null; feeCents: number; commissionCents: number; netCents: number }
