import { api } from '@/lib/api/client';
import type { BillingOverview, SubscriptionPeriod } from './types';

export interface CheckoutResponse { subscriptionId: string; approveUrl: string }

export const billingApi = {
  overview: () => api.get<BillingOverview>('tenant/billing'),
  checkout: (planCode: string, period: SubscriptionPeriod) => api.post<CheckoutResponse>('tenant/billing/checkout', { planCode, period }),
  afterReturn: (subscriptionId: string) => api.post<BillingOverview>('tenant/billing/return', { subscriptionId }),
  cancel: () => api.post<BillingOverview>('tenant/billing/cancel', {}),
  redeem: (code: string) => api.post<BillingOverview>('tenant/billing/coupon', { code }),
};
