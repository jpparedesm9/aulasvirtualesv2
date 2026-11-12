'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { certificatesApi } from './api';
import type { CertificateSettings, MyCertificate, ParticipantsFilter, ParticipantsView, SettingsInput } from './types';

/** De aquí cuelga todo lo del certificado de un curso (invalidarla refresca configuración, lista y «Tu certificado»). */
export const certificatesKey = (courseId: string) => ['certificates', courseId] as const;
export const certificateSettingsKey = (courseId: string) => [...certificatesKey(courseId), 'settings'] as const;
export const certificateParticipantsKey = (courseId: string, filter: ParticipantsFilter) => [...certificatesKey(courseId), 'participants', filter.group, filter.state] as const;
export const myCertificateKey = (courseId: string) => [...certificatesKey(courseId), 'me'] as const;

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
