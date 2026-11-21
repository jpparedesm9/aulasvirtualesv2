'use client';
import { useQuery } from '@tanstack/react-query';
import { useApiMutation } from '@/lib/api/hooks';
import { billingProfilesApi } from './api';
import { billingProfilesKey, billingProfilesScopeKey } from './keys';
import type { ProfileListing, ProfileScope, ReadableProfile, UpdateProfileBody } from './types';

export { billingProfilesKey, billingProfilesScopeKey };

export function useBillingProfiles(scope: ProfileScope, initialData?: ProfileListing) {
  return useQuery<ProfileListing>({ queryKey: billingProfilesScopeKey(scope), queryFn: () => billingProfilesApi.list(scope), initialData, staleTime: 10_000 });
}

/** Toda mutación refresca las listas de ambos ámbitos: marcar o borrar el predeterminado mueve el de otro perfil. */
const invalidate = [billingProfilesKey];

export function useUpdateBillingProfile() {
  return useApiMutation<ReadableProfile, { id: string; body: UpdateProfileBody }>((v) => billingProfilesApi.update(v.id, v.body), invalidate);
}
export function useDeleteBillingProfile() { return useApiMutation<void, string>((id) => billingProfilesApi.remove(id), invalidate); }
