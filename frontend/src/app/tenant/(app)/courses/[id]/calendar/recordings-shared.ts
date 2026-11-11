import { isApiError } from '@/lib/api/problem';

/** Códigos del backend con mensaje propio en `calendar.recordings.errors`; el resto, el genérico. */
const KNOWN_ERRORS = new Set(['RECORDING_NOT_READY', 'RECORDING_ALREADY_PUBLISHED', 'EVENT_WITHOUT_COURSE', 'RECORDING_PUBLISHED', 'UPLOAD_TOO_LARGE', 'QUOTA_EXCEEDED', 'COURSE_READ_ONLY']);

/** Clave de `calendar.recordings` con el mensaje de un error de la API. */
export const recordingErrorKey = (err: unknown): string => (isApiError(err) && KNOWN_ERRORS.has(err.code) ? `errors.${err.code}` : 'errors.generic');

/** Día corto («3 nov») de una grabación en la zona dada: lo que distingue una fila de otra en los nombres accesibles. */
export function shortDate(iso: string | null, locale: string, zone?: string): string {
  return iso ? new Intl.DateTimeFormat(locale, { timeZone: zone, day: 'numeric', month: 'short' }).format(new Date(iso)) : '';
}

/** Fecha mediana («3 nov 2026») en la zona dada. */
export function mediumDate(iso: string, locale: string, zone?: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, dateStyle: 'medium' }).format(new Date(iso));
}

/** Fecha y hora cortas («3 nov 2026, 10:00») en la zona dada. */
export function dateTime(iso: string, locale: string, zone?: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, dateStyle: 'medium', timeStyle: 'short' }).format(new Date(iso));
}

/** Enlace al ítem publicado, en el aula del curso. */
export const courseItemHref = (courseId: string, itemId: string) => `/courses/${encodeURIComponent(courseId)}/learn?item=${encodeURIComponent(itemId)}`;
