'use client';
import { useMutation, useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { certificatesApi } from './api';
import type { CertificateKind, CertificateSettings, IssuedRef, MyCertificate, MyIssuedCertificate, OrderKind, OrderProgress, ParticipantsFilter, ParticipantsView, SettingsInput } from './types';

/** De aquí cuelga todo lo del certificado de un curso (invalidarla refresca configuración, lista y «Tu certificado»). */
export const certificatesKey = (courseId: string) => ['certificates', courseId] as const;
export const certificateSettingsKey = (courseId: string) => [...certificatesKey(courseId), 'settings'] as const;
export const certificateParticipantsKey = (courseId: string, filter: ParticipantsFilter) => [...certificatesKey(courseId), 'participants', filter.group, filter.state] as const;
export const myCertificateKey = (courseId: string) => [...certificatesKey(courseId), 'me'] as const;

/** «Mis certificados» (fuera de la jerarquía de un curso: lo emitido en cualquiera). */
export const myCertificatesKey = ['certificates', 'mine'] as const;
export function useMyCertificates() {
  return useQuery<MyIssuedCertificate[]>({ queryKey: myCertificatesKey, queryFn: certificatesApi.mine });
}

export function useCertificateSettings(courseId: string) {
  return useQuery<CertificateSettings>({ queryKey: certificateSettingsKey(courseId), queryFn: () => certificatesApi.settings(courseId) });
}

/** Cambiar la configuración cambia el estado de todos: refresca también la lista y «Tu certificado». */
export function useSaveCertificateSettings(courseId: string) {
  const qc = useQueryClient();
  return useMutation<CertificateSettings, Error, SettingsInput>({
    mutationFn: (input) => certificatesApi.save(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: certificatesKey(courseId) }),
  });
}

export function useCertificateParticipants(courseId: string, filter: ParticipantsFilter, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<ParticipantsView>({ queryKey: certificateParticipantsKey(courseId, filter), queryFn: () => certificatesApi.participants(courseId, filter), enabled });
}

/** Refresca también si falla: con más de 500 personas va en varios lotes y uno pudo cambiar antes de que otro fallara. */
export function useEndorse(courseId: string) {
  const qc = useQueryClient();
  return useMutation<{ changed: number }, Error, { userIds: string[]; endorsed: boolean }>({
    mutationFn: ({ userIds, endorsed }) => certificatesApi.endorse(courseId, userIds, endorsed),
    onSettled: () => qc.invalidateQueries({ queryKey: certificatesKey(courseId) }),
  });
}

/**
 * «Tu certificado» del estudiante. La ficha lo pide también para un editor (no sabe sin coste si es estudiante: los roles llegan por
 * código), que recibe 404: sin reintento, una sola petición por vista.
 */
export function useMyCertificate(courseId: string, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<MyCertificate>({ queryKey: myCertificateKey(courseId), queryFn: () => certificatesApi.me(courseId), enabled, retry: false });
}

/** Emitir o regenerar cambia lo que muestran la lista y «Tu certificado»: se vuelve a leer todo lo del curso. */
export function useIssueCertificate(courseId: string) {
  const qc = useQueryClient();
  return useMutation<IssuedRef, Error, { userId: string; type: CertificateKind; note?: string }>({
    mutationFn: (input) => certificatesApi.issue(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: certificatesKey(courseId) }),
  });
}

export function useRegenerateCertificate(courseId: string) {
  const qc = useQueryClient();
  return useMutation<IssuedRef, Error, string>({
    mutationFn: (certificateId) => certificatesApi.regenerate(courseId, certificateId),
    onSuccess: () => qc.invalidateQueries({ queryKey: certificatesKey(courseId) }),
  });
}

export function useCreateOrders(courseId: string) {
  return useMutation<string[], Error, { kind: OrderKind; userIds?: string[] }>({ mutationFn: ({ kind, userIds }) => certificatesApi.createOrders(courseId, kind, userIds) });
}

/** Cada cuántos ms se pregunta por el avance de una orden en bloque. */
export const ORDER_POLL_MS = 2000;

export interface BulkProgress { finished: boolean; done: number; failed: number; total: number }

export interface OrdersProgress { progress: BulkProgress | null; isError: boolean; retry: () => void }

/** Avance conjunto de las órdenes (`GET orders/{id}` cada 2 s hasta que todas terminan o una consulta falla); `progress` es `null` mientras no se sabe nada de ellas. */
export function useOrdersProgress(courseId: string, orderIds: string[]): OrdersProgress {
  const results = useQueries({
    queries: orderIds.map((id) => ({
      queryKey: [...certificatesKey(courseId), 'order', id] as const,
      queryFn: () => certificatesApi.order(courseId, id),
      refetchInterval: (q: { state: { status: string; data?: OrderProgress } }) => (q.state.status === 'error' || q.state.data?.status === 'DONE' ? false : ORDER_POLL_MS),
    })),
  });
  const isError = results.some((r) => r.isError);
  const retry = () => results.forEach((r) => { if (r.isError) void r.refetch(); });
  if (orderIds.length === 0 || results.some((r) => !r.data)) return { progress: null, isError, retry };
  const data = results.map((r) => r.data!);
  return {
    progress: {
      finished: data.every((o) => o.status === 'DONE'),
      done: data.reduce((n, o) => n + o.done, 0), failed: data.reduce((n, o) => n + o.failed, 0), total: data.reduce((n, o) => n + o.total, 0),
    },
    isError, retry,
  };
}
