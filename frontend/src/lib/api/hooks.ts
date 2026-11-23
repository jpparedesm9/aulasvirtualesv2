'use client';
import { useMutation, useQuery, useQueryClient, type UseMutationOptions, type UseQueryOptions } from '@tanstack/react-query';
import { api, apiFetch } from './client';
import type { MeResponse } from '@/lib/tenant/types';

/**
 * File: hooks.ts
 *
 * TanStack Query hooks on top of <apiFetch>.
 */

/**
 * Function: useApiQuery
 *
 * `useQuery` whose load function is `apiFetch(path)`. `refetchInterval` can be a function of the current data.
 *
 * Parameters:
 *
 *    key     - Query key.
 *    path    - Path under `/bff/`.
 *    options - `enabled`, `initialData`, `placeholderData` (shown while a new key loads, e.g. `keepPreviousData`), `staleTime`, `gcTime`, `refetchInterval`.
 */
export function useApiQuery<T>(key: readonly unknown[], path: string, options: { enabled?: boolean; initialData?: T; placeholderData?: UseQueryOptions<T>['placeholderData']; staleTime?: number; gcTime?: number; refetchInterval?: number | false | ((data: T | undefined) => number | false) } = {}) {
  const { refetchInterval, ...rest } = options;
  return useQuery<T>({ queryKey: key, queryFn: () => apiFetch<T>(path), ...rest,
    ...(refetchInterval === undefined ? {} : { refetchInterval: typeof refetchInterval === 'function' ? (q) => refetchInterval(q.state.data) : refetchInterval }) });
}

/**
 * Function: useMe
 *
 * Current user (`auth/me`, key `['me']`). `enabled: false` avoids the request where in some cases it is enough to know who the user is.
 */
export function useMe({ enabled = true }: { enabled?: boolean } = {}) { return useApiQuery<MeResponse>(['me'], 'auth/me', { enabled }); }

/**
 * Function: useApiMutation
 *
 * `useMutation` that, on success, invalidates the given queries and waits for that invalidation before calling the
 * caller's `onSuccess`.
 *
 * Parameters:
 *
 *    fn         - Function that runs the mutation.
 *    invalidate - Query keys to invalidate.
 *    options    - Remaining `useMutation` options.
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
