'use client';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { calendarApi } from './api';
import { calendarKey } from './keys';
import type { CalendarPage, EditScope, EventInput, EventView } from './types';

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
