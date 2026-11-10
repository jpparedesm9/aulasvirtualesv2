'use client';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import type { BillingPlanView, BillingSettingsView, CouponView, PaymentRow, TenantBillingDetail, TenantSubscriptionRow } from '@/lib/api/types';
import {
  platformBillingApi, type CouponBatchSendBody, type CouponCreateBody, type CreditGrantBody, type ExemptionBody, type LedgerAdjustmentBody, type CouponResendBody, type CouponUpdateBody, type ManualSubscriptionBody, type PaymentsParams, type PlanCreateBody, type PlanUpdateBody,
  type SettingsUpdateBody, type SubscriptionsParams,
} from './api';
import { couponsKey, paymentsKey, plansKey, settingsKey, subscriptionsKey, tenantKey } from './keys';

/** Los datos llegan ya cargados por la página de servidor: `staleTime` evita pedirlos otra vez al montar. */
const STALE = 30_000;

export function usePlans(initialData?: BillingPlanView[]) {
  return useQuery({ queryKey: plansKey, queryFn: platformBillingApi.plans, initialData, staleTime: STALE });
}
export function useBillingSettings(initialData?: BillingSettingsView) {
  return useQuery({ queryKey: settingsKey, queryFn: platformBillingApi.settings, initialData, staleTime: STALE });
}
export function useSubscriptions(params: SubscriptionsParams, initialData?: TenantSubscriptionRow[]) {
  return useQuery({ queryKey: subscriptionsKey(params), queryFn: () => platformBillingApi.subscriptions(params), initialData, staleTime: STALE });
}
export function useTenantBilling(id: string, initialData?: TenantBillingDetail) {
  return useQuery({ queryKey: tenantKey(id), queryFn: () => platformBillingApi.tenant(id), initialData, staleTime: STALE });
}
export function usePayments(params: PaymentsParams, initialData?: PaymentRow[], enabled = true) {
  return useQuery({ queryKey: paymentsKey(params), queryFn: () => platformBillingApi.payments(params), initialData, staleTime: STALE, enabled });
}
export function useCoupons(initialData?: CouponView[]) {
  return useQuery({ queryKey: couponsKey, queryFn: platformBillingApi.coupons, initialData, staleTime: STALE });
}

// Los cambios de precio y de descuento recalculan el precio anual: los ajustes también refrescan los planes.
export function useCreatePlan() { return useApiMutation((body: PlanCreateBody) => platformBillingApi.createPlan(body), [plansKey]); }
export function useUpdatePlan() { return useApiMutation((v: { id: string; body: PlanUpdateBody }) => platformBillingApi.updatePlan(v.id, v.body), [plansKey]); }
export function useUpdateSettings() { return useApiMutation((body: SettingsUpdateBody) => platformBillingApi.updateSettings(body), [settingsKey, plansKey]); }

/** La respuesta es el detalle ya actualizado: se guarda tal cual y además se refrescan el detalle y las listas de suscripciones. */
export function useGrantSubscription(tenantId: string) {
  const qc = useQueryClient();
  return useApiMutation((body: ManualSubscriptionBody) => platformBillingApi.grant(tenantId, body), [tenantKey(tenantId), subscriptionsKey()], {
    onSuccess: (detail) => { qc.setQueryData(tenantKey(tenantId), detail); },
  });
}
export function useRevokeSubscription(tenantId: string) {
  const qc = useQueryClient();
  return useApiMutation(() => platformBillingApi.revoke(tenantId), [tenantKey(tenantId), subscriptionsKey()], {
    onSuccess: (detail) => { qc.setQueryData(tenantKey(tenantId), detail); },
  });
}
export function useSetExemption(tenantId: string) {
  return useApiMutation((body: ExemptionBody) => platformBillingApi.setExemption(tenantId, body), [tenantKey(tenantId), subscriptionsKey()]);
}
export function useGrantCredits(tenantId: string) {
  return useApiMutation((body: CreditGrantBody) => platformBillingApi.grantCredits(tenantId, body), [tenantKey(tenantId)]);
}

/** Ajuste manual del libro mayor: devuelve el saldo resultante; no hay GET de saldo, así que no invalida nada. */
export function useAdjustLedger(tenantId: string) {
  return useApiMutation((body: LedgerAdjustmentBody) => platformBillingApi.adjustLedger(tenantId, body), []);
}

/** El POST no devuelve cuerpo: el pago se marca como reembolsado en todas las listas en caché y se vuelve a pedir el resto. */
export function useMarkRefunded() {
  const qc = useQueryClient();
  return useApiMutation((paymentId: string) => platformBillingApi.refunded(paymentId), [paymentsKey(), tenantKey()], {
    onSuccess: (_d, paymentId) => {
      const mark = (rows: PaymentRow[] | undefined) => rows?.map((p) => (p.id === paymentId ? { ...p, status: 'REFUNDED' as const, refundedAt: p.refundedAt ?? new Date().toISOString() } : p));
      qc.setQueriesData<PaymentRow[]>({ queryKey: paymentsKey() }, mark);
    },
  });
}

export function useCreateCoupon() { return useApiMutation((body: CouponCreateBody) => platformBillingApi.createCoupon(body), [couponsKey]); }
export function useUpdateCoupon() { return useApiMutation((v: { id: string; body: CouponUpdateBody }) => platformBillingApi.updateCoupon(v.id, v.body), [couponsKey]); }
export function useSendCoupons() { return useApiMutation((body: CouponBatchSendBody) => platformBillingApi.sendCoupons(body), [couponsKey]); }
export function useResendCoupon() { return useApiMutation((v: { id: string; body: CouponResendBody }) => platformBillingApi.resendCoupon(v.id, v.body), [couponsKey]); }
