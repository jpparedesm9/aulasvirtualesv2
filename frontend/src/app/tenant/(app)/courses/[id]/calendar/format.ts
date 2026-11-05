import { isoToZonedLocal, zonedLocalToIso } from '@/lib/calendar/zoned';
import type { EventView } from '@/lib/calendar/types';

/** Días hacia delante que cubre la lista del calendario (y la rejilla de unidades) y días hacia atrás que añade «Ver anteriores». */
export const AHEAD_DAYS = 60;
export const PAST_DAYS = 30;

/** La ventana de «Unirse» (y cuál es la próxima clase) se reevalúa cada minuto. */
export const TICK_MS = 60_000;

/** «Unirse» se ofrece desde 15 minutos antes del inicio. */
const JOIN_LEAD_MS = 15 * 60_000;

/** Hora corta («10:00») de un instante en la zona dada (no la del navegador). */
export function formatTime(iso: string, locale: string, zone: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, hour: '2-digit', minute: '2-digit' }).format(new Date(iso));
}

/** Día («2026-11-03») de un instante en la zona dada: la clave para agrupar la lista. */
export const dayKey = (iso: string, zone: string) => isoToZonedLocal(iso, zone).slice(0, 10);

/** Cabecera del día («martes, 3 de noviembre») en la zona dada. */
export function dayHeading(iso: string, locale: string, zone: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, weekday: 'long', day: 'numeric', month: 'long' }).format(new Date(iso));
}

/** Suma días a una fecha de calendario («2026-10-20» + 60), sin zonas: aritmética sobre UTC. */
export function addDays(day: string, n: number): string {
  const [y, m, d] = day.split('-').map(Number) as [number, number, number];
  return new Date(Date.UTC(y, m - 1, d + n)).toISOString().slice(0, 10);
}

/** Instante de las 00:00 de ese día en la zona dada. */
export const startOfDay = (day: string, zone: string) => zonedLocalToIso(`${day}T00:00`, zone) ?? `${day}T00:00:00.000Z`;

/** «Entrar a la reunión» (plataforma) solo dentro de la ventana que fija el servidor: de `opensAt` a `closesAt`, ambos incluidos. */
export function canEnterMeeting(e: EventView, now: number): boolean {
  return !!e.meeting && now >= Date.parse(e.meeting.opensAt) && now <= Date.parse(e.meeting.closesAt);
}

/** «Unirse» es un enlace solo para una sesión en línea con enlace https, entre 15 min antes del inicio y el final (defensa en profundidad: nunca otro esquema). */
export function canJoin(e: EventView, now: number): boolean {
  return e.locationKind === 'ONLINE' && !!e.locationUrl?.startsWith('https://') && now >= Date.parse(e.startsAt) - JOIN_LEAD_MS && now <= Date.parse(e.endsAt);
}
