'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useDataSaver } from '@/components/app/data-saver';
import { pollInterval } from '@/lib/data-saver/poll';
import { calendarApi } from './api';
import { calendarKey } from './keys';
import type { AttendanceStatus, Attendees, CalendarPage, CohortOption, EditScope, EventInput, EventView, FeedCreated, FeedStatus, RecordingPlayback, RecordingStatus, RecordingView } from './types';

/** Eventos y fechas límite del rango [from, to); con `courseId`, solo los de ese curso (y los de la institución). */
export function useCalendarRange(from: string, to: string, courseId?: string) {
  return useQuery<CalendarPage>({ queryKey: calendarKey('range', from, to, courseId ?? null), queryFn: () => calendarApi.range(from, to, courseId) });
}

/** Próximos eventos y entregas de un curso (el bloque de la portada del curso). */
export function useUpcoming(courseId: string, limit = 3, enabled = true) {
  return useQuery<CalendarPage>({ queryKey: calendarKey('upcoming', courseId, limit), queryFn: () => calendarApi.upcoming(courseId, limit), enabled, staleTime: 30_000 });
}

export function useEvent(id: string | null) {
  return useQuery<EventView>({ queryKey: calendarKey('event', id), queryFn: () => calendarApi.get(id as string), enabled: id !== null });
}

/** Cohortes elegibles para un evento del curso (`courseId`) o de la institución (`null`). */
export function useEligibleCohorts(courseId: string | null) {
  return useQuery<CohortOption[]>({ queryKey: calendarKey('cohorts', courseId), queryFn: () => calendarApi.eligibleCohorts(courseId) });
}

/** Crea el evento en el curso, o en la institución con `courseId = null`. */
export function useCreateEvent(courseId: string | null) {
  const qc = useQueryClient();
  return useMutation<EventView, Error, EventInput>({
    mutationFn: (input) => (courseId === null ? calendarApi.createInInstitution(input) : calendarApi.createInCourse(courseId, input)),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['calendar'] }),
  });
}

export function useUpdateEvent(id: string) {
  const qc = useQueryClient();
  return useMutation<EventView, Error, { partial: Partial<EventInput>; scope: EditScope }>({
    mutationFn: ({ partial, scope }) => calendarApi.update(id, partial, scope),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['calendar'] }),
  });
}

export function useDeleteEvent() {
  const qc = useQueryClient();
  return useMutation<void, Error, { id: string; scope: EditScope }>({
    mutationFn: ({ id, scope }) => calendarApi.remove(id, scope),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['calendar'] }),
  });
}

/** «Asistiré» / «No asistiré» (`status`) o retirar la respuesta (`status: null`); `ALL` también para las siguientes de la serie. */
export function useRespond() {
  const qc = useQueryClient();
  return useMutation<unknown, Error, { id: string; status: AttendanceStatus | null; scope: EditScope }>({
    mutationFn: ({ id, status, scope }) => (status === null ? calendarApi.withdraw(id, scope) : calendarApi.respond(id, status, scope)),
    // también tras un error (p. ej. el evento terminó entretanto): la lista vuelve a mostrar lo que hay en el servidor
    onSettled: () => qc.invalidateQueries({ queryKey: ['calendar'] }),
  });
}

/** Lista de asistentes de un evento (solo para quien puede editarlo). */
export function useAttendees(id: string) {
  return useQuery<Attendees>({ queryKey: calendarKey('attendees', id), queryFn: () => calendarApi.attendees(id) });
}

/** Estado del enlace de suscripción (si existe y cuándo se usó); nunca trae el enlace. */
export function useFeedStatus(enabled: boolean) {
  return useQuery<FeedStatus>({ queryKey: calendarKey('feed'), queryFn: () => calendarApi.feedStatus(), enabled });
}

/**
 * Crea el enlace de suscripción o lo rota. La respuesta lleva el enlace, que solo debe vivir en el estado del diálogo que lo creó:
 * `gcTime: 0` lo saca de la caché de mutaciones en cuanto el diálogo se desmonta y no se guarda en ninguna caché de consultas.
 */
export function useCreateFeed() {
  const qc = useQueryClient();
  return useMutation<FeedCreated, Error, void>({
    mutationFn: () => calendarApi.createFeed(),
    gcTime: 0,
    onSuccess: () => qc.invalidateQueries({ queryKey: calendarKey('feed') }),
  });
}

/** Desactiva el enlace de suscripción. */
export function useRevokeFeed() {
  const qc = useQueryClient();
  return useMutation<void, Error, void>({
    mutationFn: () => calendarApi.revokeFeed(),
    onSuccess: () => qc.invalidateQueries({ queryKey: calendarKey('feed') }),
  });
}

const IN_PROGRESS: ReadonlySet<RecordingStatus> = new Set<RecordingStatus>(['RECORDING', 'UPLOADING', 'IMPORTING']);
/** Cada cuánto se vuelve a pedir la lista mientras alguna grabación sigue en curso. */
export const RECORDINGS_POLL_MS = 30_000;

/**
 * Grabaciones del evento. Mientras alguna fila no sea terminal (grabando, subiendo o importando) la lista se refresca sola cada 30 s (150 s con el ahorro de datos);
 * con todas terminales, o sin el panel montado (la consulta deja de tener observadores), no se pregunta más.
 */
export function useRecordings(id: string, enabled = true) {
  const { active } = useDataSaver();
  return useQuery<RecordingView[]>({
    queryKey: calendarKey('recordings', id),
    queryFn: () => calendarApi.recordings(id),
    enabled,
    refetchInterval: (query) => (query.state.data?.some((r) => IN_PROGRESS.has(r.status)) ? pollInterval(RECORDINGS_POLL_MS, active) : false),
  });
}

/**
 * Pide el enlace firmado de una grabación. Es una mutación y no una consulta a propósito: el enlace solo vive en el estado del diálogo que lo pidió
 * (`gcTime: 0` lo saca de la caché de mutaciones al desmontarse y `reset()` al cerrar), nunca en la caché de consultas ni en un registro.
 */
export function useRecordingPlayback(eventId: string) {
  return useMutation<RecordingPlayback, Error, string>({ mutationFn: (rid) => calendarApi.recordingPlayback(eventId, rid), gcTime: 0 });
}

/** Publica una grabación lista en una sección del curso; devuelve el ítem creado. */
export function usePublishRecording(eventId: string, courseId: string) {
  const qc = useQueryClient();
  return useMutation<{ itemId: string }, Error, { rid: string; sectionId: string; title: string }>({
    mutationFn: ({ rid, ...input }) => calendarApi.publishRecording(eventId, rid, input),
    // el vídeo nuevo ya existe en el curso: la pestaña de contenido (docente y alumno) lo muestra sin esperar a su próximo refresco
    // por prefijo (['material', courseId], la base de `materialKey` de lib/material): importar ese módulo aquí engordaría el bundle de /meet y el del curso
    onSuccess: () => qc.invalidateQueries({ queryKey: ['material', courseId] }),
    // también tras un error: un 409 (ya publicada, ya no lista) deja la lista en lo que de verdad hay en el servidor
    onSettled: () => qc.invalidateQueries({ queryKey: calendarKey('recordings', eventId) }),
  });
}

export function useDeleteRecording(eventId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({
    mutationFn: (rid) => calendarApi.deleteRecording(eventId, rid),
    onSettled: () => qc.invalidateQueries({ queryKey: calendarKey('recordings', eventId) }),
  });
}
