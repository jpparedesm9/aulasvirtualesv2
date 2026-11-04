'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { calendarApi } from './api';
import { calendarKey } from './keys';
import type { AttendanceStatus, Attendees, CalendarPage, CohortOption, EditScope, EventInput, EventView, FeedCreated, FeedStatus, MeetingJoin } from './types';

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

/** Entra a la reunión del evento: devuelve el token del kit de la reunión. */
export function useJoinMeeting() {
  return useMutation<MeetingJoin, Error, string>({ mutationFn: (id) => calendarApi.join(id) });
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
