import type { Deadline, EventView, MeetingView } from '@/lib/calendar/types';

/**
 * Clase en vivo el martes 3 de noviembre de 2026 a las 10:00 de Guayaquil (15:00Z), 60 min, por Zoom. `canViewAsEditor` sigue a `canEdit` salvo
 * que se dé (como el servidor fuera de un curso de solo lectura).
 */
export const event = (over: Partial<EventView> = {}): EventView => ({
  id: 'e1', courseId: 'c1', courseName: 'Matemática', title: 'Clase en vivo', description: 'Repaso de **funciones**', startsAt: '2026-11-03T15:00:00Z',
  endsAt: '2026-11-03T16:00:00Z', durationMinutes: 60, timezone: 'America/Guayaquil', locationKind: 'ONLINE', locationUrl: 'https://zoom.us/j/1',
  locationAddress: null, coverUrl: null, createdBy: { id: 'u1', name: 'Ana Pérez' }, canEdit: false, canViewAsEditor: over.canEdit ?? false, sequence: 0, series: null, detached: false,
  attendance: { going: 0, notGoing: 0, mine: null, canRespond: false }, cohort: null, group: null, meeting: null, section: null, ...over,
});

/** Una ocurrencia de «Clase en vivo» que se repite martes y jueves, 6 veces (martes 3 de noviembre de 2026, 10:00 de Guayaquil). */
export const weeklyOccurrence = (over: Partial<EventView> = {}): EventView => event({
  series: { id: 's1', freq: 'WEEKLY', interval: 1, weekdays: ['TU', 'TH'], until: null, count: 6, startDate: '2026-11-03' }, detached: false, ...over,
});

/** Entrega de una tarea del aula: 04:59Z del viernes 6 = 23:59 del jueves 5 en Guayaquil. */
export const deadline = (over: Partial<Deadline> = {}): Deadline => ({
  kind: 'ASSIGNMENT', courseId: 'c1', itemId: 'i9', title: 'Práctica 3', at: '2026-11-06T04:59:00Z', href: '/courses/c1/learn?item=i9', ...over,
});

/** Reunión en la plataforma de la «Clase en vivo» (15:00Z–16:00Z): abre 15 min antes y cierra 15 min después. */
export const platformMeeting = (over: Partial<MeetingView> = {}): MeetingView => ({
  provider: 'REALTIMEKIT', live: false, joinable: false, opensAt: '2026-11-03T14:45:00Z', closesAt: '2026-11-03T16:15:00Z', ...over,
});
