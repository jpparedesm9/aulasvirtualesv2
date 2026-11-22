'use client';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { membershipApi, type MembersParams, type PageParams } from './api';
import { cancelPreviewKey, incomeKey, membersKey, membershipKey, membershipPaymentsKey, myMembershipKey, offerKey } from './keys';
import type { CancelBody, IncomeView, JoinProvider, MemberCancelBody, MyMembership, OfferUpdate, OfferView } from './types';

/**
 * File: membership/hooks.ts
 *
 * Hooks de la membresía: la del miembro (alta, renovación, baja, mantener) y la administración (oferta, ingresos, miembros y pagos).
 */

/**
 * Function: useMyMembership
 *
 * Oferta pública y suscripción del miembro con sesión; fresca durante 10 s.
 */
export function useMyMembership(initialData?: MyMembership) {
  return useQuery<MyMembership>({ queryKey: myMembershipKey, queryFn: membershipApi.me, initialData, staleTime: 10_000 });
}
export function useJoinSignedIn() { return useApiMutation((provider: JoinProvider | void) => membershipApi.joinSignedIn(provider ?? undefined), [myMembershipKey]); }
/** «Renovar» una membresía de PagoPlux: crea (o retoma) el cobro y devuelve la ruta de `/pagar`; la vista se relee al volver de pagar. */
export function useRenewMembership() { return useApiMutation(() => membershipApi.renew()); }
export function useCancelMembership() { return useApiMutation((body: CancelBody | void) => membershipApi.cancel(body ?? {}), [membershipKey]); }
/** «Mantener mi suscripción»: devuelve el enlace de aprobación en PayPal (no cambia nada hasta que se apruebe). */
export function useKeepMembership() { return useApiMutation(() => membershipApi.keep()); }
/**
 * Function: useCancelPreview
 *
 * Vista previa de cancelar a un miembro (administración). Sin reintentos: un 404 es «no tiene suscripción abierta».
 */
export function useCancelPreview(userId: string, enabled = true) {
  return useQuery({ queryKey: cancelPreviewKey(userId), queryFn: () => membershipApi.cancelPreview(userId), enabled, retry: false, staleTime: 0, gcTime: 0 });
}
export function useCancelMember(userId: string) { return useApiMutation((body: MemberCancelBody) => membershipApi.cancelMember(userId, body), [membershipKey]); }

export function useOffer(initialData?: OfferView) {
  return useQuery<OfferView>({ queryKey: offerKey, queryFn: membershipApi.offer, initialData, staleTime: 10_000 });
}
export function useUpdateOffer() { return useApiMutation((body: OfferUpdate) => membershipApi.updateOffer(body), [membershipKey]); }

export function useIncome(initialData?: IncomeView) {
  return useQuery<IncomeView>({ queryKey: incomeKey, queryFn: membershipApi.income, initialData, staleTime: 30_000 });
}
export function useMembers(params: MembersParams) {
  return useQuery({ queryKey: membersKey(params), queryFn: () => membershipApi.members(params), placeholderData: keepPreviousData });
}
export function useMembershipPayments(params: PageParams) {
  return useQuery({ queryKey: membershipPaymentsKey(params), queryFn: () => membershipApi.payments(params), placeholderData: keepPreviousData });
}

export { membershipKey };
