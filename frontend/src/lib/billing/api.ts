import { api } from '@/lib/api/client';
import type { BillingOverview, ChangePreview, SubscriptionPeriod } from './types';

export interface CheckoutResponse { subscriptionId: string; approveUrl: string }
export interface PackCheckoutResponse { orderId: string; approveUrl: string }

export const billingApi = {
  overview: () => api.get<BillingOverview>('tenant/billing'),
  checkout: (planCode: string, period: SubscriptionPeriod) => api.post<CheckoutResponse>('tenant/billing/checkout', { planCode, period }),
  preview: (planCode: string, period: SubscriptionPeriod) =>
    api.get<ChangePreview>(`tenant/billing/checkout/preview?planCode=${encodeURIComponent(planCode)}&period=${encodeURIComponent(period)}`),
  afterReturn: (subscriptionId: string) => api.post<BillingOverview>('tenant/billing/return', { subscriptionId }),
  cancel: () => api.post<BillingOverview>('tenant/billing/cancel', {}),
  redeem: (code: string) => api.post<BillingOverview>('tenant/billing/coupon', { code }),
  packCheckout: (code: string) => api.post<PackCheckoutResponse>(`tenant/billing/packs/${encodeURIComponent(code)}/checkout`, {}),
  packReturn: (orderId: string) => api.post<BillingOverview>('tenant/billing/packs/return', { orderId }),
};
