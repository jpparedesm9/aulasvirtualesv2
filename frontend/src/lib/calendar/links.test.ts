import { googleCalendarHref } from './links';

const base = { id: 'e1', courseId: null, courseName: null, description: 'Traer dudas', durationMinutes: 60, timezone: 'UTC', locationKind: 'ONLINE' as const, locationAddress: null, coverUrl: null, createdBy: { id: 'u', name: 'Luis' }, canEdit: false, canViewAsEditor: false, sequence: 0, series: null, detached: false, attendance: { going: 0, notGoing: 0, mine: null, canRespond: false }, cohort: null, group: null, meeting: null, section: null };

it('builds a Google Calendar link with UTC dates and the join url', () => {
  const u = new URL(googleCalendarHref({ ...base, title: 'Clase & más', startsAt: '2026-11-03T15:00:00Z', endsAt: '2026-11-03T16:00:00Z', locationUrl: 'https://zoom.us/j/1' }));
  expect(u.origin + u.pathname).toBe('https://calendar.google.com/calendar/render');
  expect(u.searchParams.get('action')).toBe('TEMPLATE');
  expect(u.searchParams.get('text')).toBe('Clase & más');
  expect(u.searchParams.get('dates')).toBe('20261103T150000Z/20261103T160000Z');
  expect(u.searchParams.get('location')).toBe('https://zoom.us/j/1');
  expect(u.searchParams.get('details')).toBe('Traer dudas');
});
