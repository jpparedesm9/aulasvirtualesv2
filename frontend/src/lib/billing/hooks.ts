'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { billingApi } from './api';
import { billingOverviewKey, billingPreviewKey } from './keys';
import type { BillingOverview, ChangePreview, PlanCancelBody, SubscriptionPeriod } from './types';

export { billingOverviewKey };

export function useBillingOverview(initialData?: BillingOverview) {
  return useQuery<BillingOverview>({ queryKey: billingOverviewKey, queryFn: billingApi.overview, initialData, staleTime: 10_000 });
}

/**
 * Previsualización del cambio a `target` (nulo = no se consulta). Siempre fresca: el crédito depende del momento. Sin reintentos: si
 * falla, el diálogo sigue con un texto neutro en lugar de esperar.
 */
export function useChangePreview(target: { planCode: string; period: SubscriptionPeriod } | null) {
  return useQuery<ChangePreview>({
    queryKey: billingPreviewKey(target?.planCode ?? '', target?.period ?? ''),
    queryFn: () => billingApi.preview(target!.planCode, target!.period),
    enabled: target !== null, staleTime: 0, gcTime: 0, retry: false,
  });
}

/** El plan cambia el derecho que expone `/me`: toda mutación refresca también la sesión. */
const invalidate = [billingOverviewKey, ['me'] as const];

export function useCheckout() { return useApiMutation((v: { planCode: string; period: SubscriptionPeriod }) => billingApi.checkout(v.planCode, v.period), invalidate); }
export function useAfterReturn() { return useApiMutation((subscriptionId: string) => billingApi.afterReturn(subscriptionId), invalidate); }
export function useCancelPlan() { return useApiMutation((body: PlanCancelBody = {}) => billingApi.cancel(body), invalidate); }
export function useKeepPlan() { return useApiMutation(() => billingApi.keep(), invalidate); }
export function useRedeemCoupon() { return useApiMutation((code: string) => billingApi.redeem(code), invalidate); }
export function usePackCheckout() { return useApiMutation((code: string) => billingApi.packCheckout(code), invalidate); }
export function usePackReturn() { return useApiMutation((orderId: string) => billingApi.packReturn(orderId), invalidate); }
