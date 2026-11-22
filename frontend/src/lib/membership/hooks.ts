'use client';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { membershipApi, type MembersParams, type PageParams } from './api';
import { cancelPreviewKey, incomeKey, membersKey, membershipKey, membershipPaymentsKey, myMembershipKey, offerKey } from './keys';
import type { CancelBody, IncomeView, JoinProvider, MemberCancelBody, MyMembership, OfferUpdate, OfferView } from './types';

/**
 * File: membership/hooks.ts
 *
 * Membership hooks: the member's (sign-up, renewal, cancellation, keep) and the administration's (offer, income, members and payments).
 */

/**
 * Function: useMyMembership
 *
 * Public offer and subscription of the signed-in member; fresh for 10 s.
 */
export function useMyMembership(initialData?: MyMembership) {
  return useQuery<MyMembership>({ queryKey: myMembershipKey, queryFn: membershipApi.me, initialData, staleTime: 10_000 });
}
export function useJoinSignedIn() { return useApiMutation((provider: JoinProvider | void) => membershipApi.joinSignedIn(provider ?? undefined), [myMembershipKey]); }
/** «Renovar» a PagoPlux membership: creates (or resumes) the charge and returns the `/pagar` route; the view is re-read when coming back from paying. */
export function useRenewMembership() { return useApiMutation(() => membershipApi.renew()); }
export function useCancelMembership() { return useApiMutation((body: CancelBody | void) => membershipApi.cancel(body ?? {}), [membershipKey]); }
/** «Mantener mi suscripción»: returns the approval link in PayPal (nothing changes until it is approved). */
export function useKeepMembership() { return useApiMutation(() => membershipApi.keep()); }
/**
 * Function: useCancelPreview
 *
 * Preview of cancelling a member (administration). No retries: a 404 means «no tiene suscripción abierta».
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
