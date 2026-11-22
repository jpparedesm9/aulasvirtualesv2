'use client';
import { useMutation, useQuery, useQueryClient, type UseMutationOptions } from '@tanstack/react-query';
import { api, apiFetch } from './client';
import type { MeResponse } from '@/lib/tenant/types';

/**
 * File: hooks.ts
 *
 * Hooks de TanStack Query sobre <apiFetch>.
 */

/**
 * Function: useApiQuery
 *
 * `useQuery` cuya función de carga es `apiFetch(path)`. `refetchInterval` puede ser función del dato actual.
 *
 * Parameters:
 *
 *    key     - Clave de la consulta.
 *    path    - Ruta bajo `/bff/`.
 *    options - `enabled`, `initialData`, `staleTime`, `gcTime`, `refetchInterval`.
 */
export function useApiQuery<T>(key: readonly unknown[], path: string, options: { enabled?: boolean; initialData?: T; staleTime?: number; gcTime?: number; refetchInterval?: number | false | ((data: T | undefined) => number | false) } = {}) {
  const { refetchInterval, ...rest } = options;
  return useQuery<T>({ queryKey: key, queryFn: () => apiFetch<T>(path), ...rest,
    ...(refetchInterval === undefined ? {} : { refetchInterval: typeof refetchInterval === 'function' ? (q) => refetchInterval(q.state.data) : refetchInterval }) });
}

/**
 * Function: useMe
 *
 * Usuario actual (`auth/me`, clave `['me']`). `enabled: false` evita la petición donde solo hace falta saber quién es el usuario en algunos casos.
 */
export function useMe({ enabled = true }: { enabled?: boolean } = {}) { return useApiQuery<MeResponse>(['me'], 'auth/me', { enabled }); }

/**
 * Function: useApiMutation
 *
 * `useMutation` que, al terminar bien, invalida las consultas indicadas y espera esa invalidación antes de llamar al
 * `onSuccess` del llamador.
 *
 * Parameters:
 *
 *    fn         - Función que ejecuta la mutación.
 *    invalidate - Claves de consulta a invalidar.
 *    options    - Resto de opciones de `useMutation`.
 */
export function useApiMutation<TOut, TIn = void>(fn: (input: TIn) => Promise<TOut>, invalidate: readonly (readonly unknown[])[] = [], options: Omit<UseMutationOptions<TOut, Error, TIn>, 'mutationFn'> = {}) {
  const qc = useQueryClient();
  return useMutation<TOut, Error, TIn>({
    ...options,
    mutationFn: fn,
    onSuccess: async (data, vars, ctx, mutation) => {
      await Promise.all(invalidate.map((k) => qc.invalidateQueries({ queryKey: [...k] })));
      await options.onSuccess?.(data, vars, ctx, mutation);
    },
  });
}

export { api };
