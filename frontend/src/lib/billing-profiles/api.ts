import { api } from '@/lib/api/client';
import type { CreateProfileBody, ProfileListing, ProfileScope, ReadableProfile, UpdateProfileBody } from './types';

/** Crear y editar devuelven el perfil recién cifrado con la clave vigente: siempre legible, con los datos tal como se guardaron. */
export const billingProfilesApi = {
  list: (scope: ProfileScope) => api.get<ProfileListing>(`tenant/billing-profiles?scope=${encodeURIComponent(scope)}`),
  create: (body: CreateProfileBody) => api.post<ReadableProfile>('tenant/billing-profiles', body),
  update: (id: string, body: UpdateProfileBody) => api.put<ReadableProfile>(`tenant/billing-profiles/${encodeURIComponent(id)}`, body),
  remove: (id: string) => api.delete<void>(`tenant/billing-profiles/${encodeURIComponent(id)}`),
};
