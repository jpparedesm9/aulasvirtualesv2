import { api } from '@/lib/api/client';
import type { BillingProfile, CreateProfileBody, ProfileListing, ProfileScope, UpdateProfileBody } from './types';

export const billingProfilesApi = {
  list: (scope: ProfileScope) => api.get<ProfileListing>(`tenant/billing-profiles?scope=${encodeURIComponent(scope)}`),
  create: (body: CreateProfileBody) => api.post<BillingProfile>('tenant/billing-profiles', body),
  update: (id: string, body: UpdateProfileBody) => api.put<BillingProfile>(`tenant/billing-profiles/${encodeURIComponent(id)}`, body),
  remove: (id: string) => api.delete<void>(`tenant/billing-profiles/${encodeURIComponent(id)}`),
};
