'use client';
import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { membershipApi, type MembersParams, type PageParams } from './api';
import { incomeKey, membersKey, membershipKey, membershipPaymentsKey, myMembershipKey, offerKey } from './keys';
import type { IncomeView, MyMembership, OfferUpdate, OfferView } from './types';

export function useMyMembership(initialData?: MyMembership) {
  return useQuery<MyMembership>({ queryKey: myMembershipKey, queryFn: membershipApi.me, initialData, staleTime: 10_000 });
}
export function useJoinSignedIn() { return useApiMutation(() => membershipApi.joinSignedIn(), [myMembershipKey]); }
export function useCancelMembership() { return useApiMutation(() => membershipApi.cancel(), [membershipKey]); }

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
