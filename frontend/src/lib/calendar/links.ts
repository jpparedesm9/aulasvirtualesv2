import type { EventView } from './types';

const stamp = (iso: string) => new Date(iso).toISOString().replace(/[-:]/g, '').replace(/\.\d{3}/, '');

/**
 * Function: googleCalendarHref
 *
 * Enlace «Añadir a Google Calendar» (plantilla con fechas en UTC y el enlace de la sesión o la dirección como lugar).
 */
export function googleCalendarHref(e: EventView): string {
  const q = new URLSearchParams({ action: 'TEMPLATE', text: e.title, dates: `${stamp(e.startsAt)}/${stamp(e.endsAt)}` });
  if (e.description) q.set('details', e.description);
  const location = e.locationKind === 'ONLINE' ? e.locationUrl : e.locationAddress;
  if (location) q.set('location', location);
  return `https://calendar.google.com/calendar/render?${q.toString()}`;
}
