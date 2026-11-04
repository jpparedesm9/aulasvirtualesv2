import { api } from '@/lib/api/client';
import type { AttendanceStatus, Attendees, CalendarPage, CohortOption, EditScope, EventInput, EventView, FeedCreated, FeedStatus, MeetingJoin, RecordingPlayback, RecordingView } from './types';

const enc = encodeURIComponent;

/** Cliente del calendario (a través del BFF: `/bff/tenant/calendar`, `/bff/tenant/events/…`). */
export const calendarApi = {
  range: (from: string, to: string, courseId?: string) => {
    const q = new URLSearchParams({ from, to });
    if (courseId) q.set('courseId', courseId);
    return api.get<CalendarPage>(`tenant/calendar?${q.toString()}`);
  },
  upcoming: (courseId: string, limit: number) => api.get<CalendarPage>(`tenant/courses/${enc(courseId)}/calendar/upcoming?limit=${limit}`),
  /** Cohortes que se pueden elegir al crear un evento: las del curso con matriculados (con `courseId`) o todas las de la institución. */
  eligibleCohorts: (courseId: string | null) => api.get<CohortOption[]>(`tenant/calendar/cohorts${courseId ? `?courseId=${enc(courseId)}` : ''}`),
  get: (id: string) => api.get<EventView>(`tenant/events/${enc(id)}`),
  createInCourse: (courseId: string, input: EventInput) => api.post<EventView>(`tenant/courses/${enc(courseId)}/events`, input),
  createInInstitution: (input: EventInput) => api.post<EventView>('tenant/events', input),
  update: (id: string, partial: Partial<EventInput>, scope: EditScope = 'THIS') => api.patch<EventView>(`tenant/events/${enc(id)}?scope=${scope}`, partial),
  remove: (id: string, scope: EditScope = 'THIS') => api.delete<void>(`tenant/events/${enc(id)}?scope=${scope}`),
  respond: (id: string, status: AttendanceStatus, scope: EditScope = 'THIS') =>
    api.put<EventView>(`tenant/events/${enc(id)}/attendance?scope=${scope}`, { status }),
  withdraw: (id: string, scope: EditScope = 'THIS') => api.delete<void>(`tenant/events/${enc(id)}/attendance?scope=${scope}`),
  attendees: (id: string) => api.get<Attendees>(`tenant/events/${enc(id)}/attendees`),
  /** Pide la credencial para entrar a la reunión del evento (409 si está cerrada o aún no abre). */
  join: (id: string) => api.post<MeetingJoin>(`tenant/events/${enc(id)}/meeting/join`),
  /** Grabaciones de la reunión del evento (solo quien puede editarlo). */
  recordings: (id: string) => api.get<RecordingView[]>(`tenant/events/${enc(id)}/recordings`),
  /** Enlace firmado y temporal para reproducir una grabación lista (409 `RECORDING_NOT_READY` si aún no lo está). */
  recordingPlayback: (id: string, rid: string) => api.get<RecordingPlayback>(`tenant/events/${enc(id)}/recordings/${enc(rid)}/playback`),
  /** Publica la grabación como vídeo de una sección del curso. */
  publishRecording: (id: string, rid: string, input: { sectionId: string; title: string }) =>
    api.post<{ itemId: string }>(`tenant/events/${enc(id)}/recordings/${enc(rid)}/publish`, input),
  deleteRecording: (id: string, rid: string) => api.delete<void>(`tenant/events/${enc(id)}/recordings/${enc(rid)}`),
  /** Si hay un enlace de suscripción activo y cuándo se usó por última vez (nunca el enlace). */
  feedStatus: () => api.get<FeedStatus>('tenant/calendar/feed'),
  /** Crea el enlace de suscripción o, si ya había uno, lo rota (el anterior deja de funcionar). Es la única respuesta que lleva el enlace. */
  createFeed: () => api.post<FeedCreated>('tenant/calendar/feed'),
  /** Desactiva el enlace de suscripción (idempotente). */
  revokeFeed: () => api.delete<void>('tenant/calendar/feed'),
  /** Enlace directo (navegación del navegador, no `fetch`) a la descarga `.ics` del evento; con `ALL`, todas las ocurrencias futuras de la serie. */
  icsHref: (id: string, scope: EditScope = 'THIS') => `/bff/tenant/events/${enc(id)}.ics${scope === 'ALL' ? '?scope=ALL' : ''}`,
};
