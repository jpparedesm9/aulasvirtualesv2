import { api } from '@/lib/api/client';
import { qs } from './query';
import type {
  BillingPeriod, BillingPlanKind, BillingPlanView, BillingSettingsView, CouponBatchResult, CouponView, PaymentRow, TenantBillingDetail, TenantSubscriptionRow,
} from '@/lib/api/types';

/** Cuerpo de `POST /plans` (backend: `BillingDtos.PlanCreate`). `maxUsers` obligatorio en TIERED y ausente en COMMUNITY. */
export interface PlanCreateBody {
  code: string; name: string; kind: Exclude<BillingPlanKind, 'FREE'>; maxUsers?: number; monthlyPriceCents: number;
  annualAllowed?: boolean; active?: boolean; sortOrder?: number; description?: string;
}
/** Cuerpo de `PATCH /plans/{id}`: solo viajan los campos que cambian. `code` y `kind` no se pueden cambiar. */
export interface PlanUpdateBody {
  name?: string; maxUsers?: number; monthlyPriceCents?: number; annualAllowed?: boolean; active?: boolean; sortOrder?: number; description?: string;
}
export type SettingsUpdateBody = Partial<BillingSettingsView>;
export interface ManualSubscriptionBody { planCode: string; period: BillingPeriod; periodEnd: string; note?: string }
export interface CouponCreateBody { code?: string; planCode: string; period: BillingPeriod; maxRedemptions: number; expiresAt?: string; note?: string; grantDays?: number }
export interface CouponBatchSendBody { emails: string[]; planCode: string; period: BillingPeriod; grantDays?: number; expiresAt?: string; note?: string; message?: string; locale?: 'es' | 'en' }
export interface CouponResendBody { message?: string; locale?: 'es' | 'en' }
export interface CouponUpdateBody { active?: boolean; expiresAt?: string; clearExpiry?: boolean; maxRedemptions?: number; note?: string }

export interface SubscriptionsParams { status?: string; query?: string; page?: number; size?: number }
export interface PaymentsParams { from?: string; to?: string; tenantId?: string; page?: number; size?: number }

const enc = encodeURIComponent;

/** Cliente del portal de cobros (BFF → `/api/platform/billing/**`, solo PLATFORM_ADMIN). */
export const platformBillingApi = {
  plans: () => api.get<BillingPlanView[]>('platform/billing/plans'),
  createPlan: (body: PlanCreateBody) => api.post<BillingPlanView>('platform/billing/plans', body),
  updatePlan: (id: string, body: PlanUpdateBody) => api.patch<BillingPlanView>(`platform/billing/plans/${enc(id)}`, body),
  settings: () => api.get<BillingSettingsView>('platform/billing/settings'),
  updateSettings: (body: SettingsUpdateBody) => api.put<BillingSettingsView>('platform/billing/settings', body),
  subscriptions: (params: SubscriptionsParams = {}) => api.get<TenantSubscriptionRow[]>(`platform/billing/subscriptions${qs(params)}`),
  tenant: (id: string) => api.get<TenantBillingDetail>(`platform/billing/tenants/${enc(id)}`),
  grant: (id: string, body: ManualSubscriptionBody) => api.post<TenantBillingDetail>(`platform/billing/tenants/${enc(id)}/subscription`, body),
  revoke: (id: string) => api.delete<TenantBillingDetail>(`platform/billing/tenants/${enc(id)}/subscription`),
  payments: (params: PaymentsParams = {}) => api.get<PaymentRow[]>(`platform/billing/payments${qs(params)}`),
  refunded: (paymentId: string) => api.post<void>(`platform/billing/payments/${enc(paymentId)}/refunded`),
  coupons: () => api.get<CouponView[]>('platform/billing/coupons'),
  createCoupon: (body: CouponCreateBody) => api.post<CouponView>('platform/billing/coupons', body),
  updateCoupon: (id: string, body: CouponUpdateBody) => api.patch<CouponView>(`platform/billing/coupons/${enc(id)}`, body),
  sendCoupons: (body: CouponBatchSendBody) => api.post<CouponBatchResult>('platform/billing/coupons/send', body),
  resendCoupon: (id: string, body: CouponResendBody) => api.post<CouponView>(`platform/billing/coupons/${enc(id)}/send`, body),
};
