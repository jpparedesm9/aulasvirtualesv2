'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { billingApi } from './api';
import { billingOverviewKey, billingPreviewKey } from './keys';
import type { BillingOverview, ChangePreview, PlanCancelBody, SubscriptionPeriod } from './types';

export { billingOverviewKey };

/**
 * Function: useBillingOverview
 *
 * Plan, usage, payments and catalog of the institution (`tenant/billing`); considered fresh for 10 s. `initialData` allows starting from what the
 * server already loaded.
 */
export function useBillingOverview(initialData?: BillingOverview) {
  return useQuery<BillingOverview>({ queryKey: billingOverviewKey, queryFn: billingApi.overview, initialData, staleTime: 10_000 });
}

/**
 * Function: useChangePreview
 *
 * Preview of the change to `target` (null = not queried). Always fresh: the credit depends on the moment. No retries: if it
 * fails, the dialog continues with a neutral text instead of waiting.
 */
export function useChangePreview(target: { planCode: string; period: SubscriptionPeriod } | null) {
  return useQuery<ChangePreview>({
    queryKey: billingPreviewKey(target?.planCode ?? '', target?.period ?? ''),
    queryFn: () => billingApi.preview(target!.planCode, target!.period),
    enabled: target !== null, staleTime: 0, gcTime: 0, retry: false,
  });
}

/**
 * Constant: invalidate
 *
 * The plan changes the entitlement that `/me` exposes: every mutation also refreshes the session.
 */
const invalidate = [billingOverviewKey, ['me'] as const];

export function useAfterReturn() { return useApiMutation((subscriptionId: string) => billingApi.afterReturn(subscriptionId), invalidate); }
export function useCancelPlan() { return useApiMutation((body: PlanCancelBody = {}) => billingApi.cancel(body), invalidate); }
export function useKeepPlan() { return useApiMutation(() => billingApi.keep(), invalidate); }
export function useRedeemCoupon() { return useApiMutation((code: string) => billingApi.redeem(code), invalidate); }
export function usePackReturn() { return useApiMutation((orderId: string) => billingApi.packReturn(orderId), invalidate); }
