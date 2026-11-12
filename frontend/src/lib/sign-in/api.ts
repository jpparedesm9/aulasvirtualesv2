import { api } from '@/lib/api/client';
import { isApiError } from '@/lib/api/problem';
import type { ExternalIdentity, SignInFieldError, SignInProvider, UpdateSignIn } from './types';

const base = (userId?: string) => (userId ? `tenant/users/${encodeURIComponent(userId)}/identities` : 'auth/me/identities');

/** Cliente de «Inicio de sesión» (a través del BFF: `/bff/tenant/sign-in/…`); la lectura la hace la página en el servidor. */
export const signInApi = {
  update: (provider: string, input: UpdateSignIn) => api.put<SignInProvider>(`tenant/sign-in/${encodeURIComponent(provider)}`, input),
};

/** Vínculos con proveedores: los de la persona que llama, o los de otra cuenta si se da `userId` (`users:manage`). */
export const identitiesApi = {
  list: (userId?: string) => api.get<ExternalIdentity[]>(base(userId)),
  remove: (provider: string, userId?: string) => api.delete<void>(`${base(userId)}/${encodeURIComponent(provider)}`),
};

/** Los errores por campo del 422 (`errors[]` con `reason`, no con `message`: `parseProblem` no los vuelca a `fieldErrors`). */
export function signInFieldErrors(e: unknown): SignInFieldError[] {
  if (!isApiError(e) || e.code !== 'VALIDATION') return [];
  const raw = (e.problem as { errors?: unknown } | undefined)?.errors;
  return Array.isArray(raw) ? raw.filter((x): x is SignInFieldError => typeof x?.field === 'string' && typeof x?.reason === 'string') : [];
}
