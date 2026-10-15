import { api } from '@/lib/api/client';
import type { CalendarPage, EventInput, EventView } from './types';

const enc = encodeURIComponent;

/** Cliente del calendario (a través del BFF: `/bff/tenant/calendar`, `/bff/tenant/events/…`). */
export const calendarApi = {
  range: (from: string, to: string, courseId?: string) => {
    const q = new URLSearchParams({ from, to });
    if (courseId) q.set('courseId', courseId);
    return api.get<CalendarPage>(`tenant/calendar?${q.toString()}`);
  },
  upcoming: (courseId: string, limit: number) => api.get<CalendarPage>(`tenant/courses/${enc(courseId)}/calendar/upcoming?limit=${limit}`),
  get: (id: string) => api.get<EventView>(`tenant/events/${enc(id)}`),
  createInCourse: (courseId: string, input: EventInput) => api.post<EventView>(`tenant/courses/${enc(courseId)}/events`, input),
  createInInstitution: (input: EventInput) => api.post<EventView>('tenant/events', input),
  update: (id: string, partial: Partial<EventInput>) => api.patch<EventView>(`tenant/events/${enc(id)}`, partial),
  remove: (id: string) => api.delete<void>(`tenant/events/${enc(id)}`),
  /** Enlace directo (navegación del navegador, no `fetch`) a la descarga `.ics` del evento. */
  icsHref: (id: string) => `/bff/tenant/events/${enc(id)}.ics`,
};
