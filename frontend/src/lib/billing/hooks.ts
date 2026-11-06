'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { billingApi } from './api';
import { billingOverviewKey } from './keys';
import type { BillingOverview, SubscriptionPeriod } from './types';

export { billingOverviewKey };

export function useBillingOverview(initialData?: BillingOverview) {
  return useQuery<BillingOverview>({ queryKey: billingOverviewKey, queryFn: billingApi.overview, initialData, staleTime: 10_000 });
}

/** El plan cambia el derecho que expone `/me`: toda mutación refresca también la sesión. */
const invalidate = [billingOverviewKey, ['me'] as const];

export function useCheckout() { return useApiMutation((v: { planCode: string; period: SubscriptionPeriod }) => billingApi.checkout(v.planCode, v.period), invalidate); }
export function useAfterReturn() { return useApiMutation((subscriptionId: string) => billingApi.afterReturn(subscriptionId), invalidate); }
export function useCancelPlan() { return useApiMutation(() => billingApi.cancel(), invalidate); }
export function useRedeemCoupon() { return useApiMutation((code: string) => billingApi.redeem(code), invalidate); }
export function usePackCheckout() { return useApiMutation((code: string) => billingApi.packCheckout(code), invalidate); }
export function usePackReturn() { return useApiMutation((orderId: string) => billingApi.packReturn(orderId), invalidate); }
