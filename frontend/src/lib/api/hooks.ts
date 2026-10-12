'use client';
import { useMutation, useQuery, useQueryClient, type UseMutationOptions } from '@tanstack/react-query';
import { api, apiFetch } from './client';
import type { MeResponse } from '@/lib/tenant/types';

export function useApiQuery<T>(key: readonly unknown[], path: string, options: { enabled?: boolean; initialData?: T; staleTime?: number; gcTime?: number; refetchInterval?: number | false | ((data: T | undefined) => number | false) } = {}) {
  const { refetchInterval, ...rest } = options;
  return useQuery<T>({ queryKey: key, queryFn: () => apiFetch<T>(path), ...rest,
    ...(refetchInterval === undefined ? {} : { refetchInterval: typeof refetchInterval === 'function' ? (q) => refetchInterval(q.state.data) : refetchInterval }) });
}

/** `enabled: false` evita la petición donde solo hace falta saber quién es el usuario en algunos casos. */
export function useMe({ enabled = true }: { enabled?: boolean } = {}) { return useApiQuery<MeResponse>(['me'], 'auth/me', { enabled }); }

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
