'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { identitiesApi, signInApi } from './api';
import type { ExternalIdentity, SignInProvider, UpdateSignIn } from './types';

export const identitiesKey = (userId?: string) => ['identities', userId ?? 'me'] as const;

/** Guarda la configuración de un proveedor; devuelve la vista ya normalizada por el servidor (dominios en minúsculas, sin repetidos). */
export function useUpdateSignIn() {
  return useMutation<SignInProvider, Error, { provider: string; input: UpdateSignIn }>({ mutationFn: ({ provider, input }) => signInApi.update(provider, input) });
}

export function useIdentities(userId?: string) {
  return useQuery<ExternalIdentity[]>({ queryKey: identitiesKey(userId), queryFn: () => identitiesApi.list(userId) });
}

export function useRemoveIdentity(userId?: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({ mutationFn: (provider) => identitiesApi.remove(provider, userId), onSuccess: () => qc.invalidateQueries({ queryKey: identitiesKey(userId) }) });
}
