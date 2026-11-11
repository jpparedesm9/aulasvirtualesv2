'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { periodsApi } from './api';
import type { CreatePeriodInput, PeriodDto, PeriodStatus, UpdatePeriodInput } from './types';

export const periodsKey = ['periods'] as const;

export function usePeriods({ initialData, enabled = true }: { initialData?: PeriodDto[]; enabled?: boolean } = {}) {
  return useQuery<PeriodDto[]>({ queryKey: periodsKey, queryFn: periodsApi.list, initialData, enabled });
}

export function useCreatePeriod() {
  const qc = useQueryClient();
  return useMutation<PeriodDto, Error, CreatePeriodInput>({ mutationFn: periodsApi.create, onSuccess: () => qc.invalidateQueries({ queryKey: periodsKey }) });
}

export function useUpdatePeriod() {
  const qc = useQueryClient();
  return useMutation<PeriodDto, Error, { id: string; input: UpdatePeriodInput }>({
    mutationFn: ({ id, input }) => periodsApi.update(id, input), onSuccess: () => qc.invalidateQueries({ queryKey: periodsKey }),
  });
}

/** Cerrar o reabrir cambia el solo lectura de los cursos del periodo: también se refrescan los cursos. */
export function useSetPeriodStatus() {
  const qc = useQueryClient();
  return useMutation<PeriodDto, Error, { id: string; status: PeriodStatus }>({
    mutationFn: ({ id, status }) => periodsApi.setStatus(id, status),
    onSuccess: () => Promise.all([periodsKey, ['courses'], ['course']].map((queryKey) => qc.invalidateQueries({ queryKey }))),
  });
}

export function useDeletePeriod() {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({ mutationFn: periodsApi.remove, onSuccess: () => qc.invalidateQueries({ queryKey: periodsKey }) });
}
