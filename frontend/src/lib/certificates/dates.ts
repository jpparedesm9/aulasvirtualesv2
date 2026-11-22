/**
 * Function: formatDay
 *
 * A server `yyyy-MM-dd` day as a calendar date: no time-zone conversion (it is the day printed on the certificate).
 */
export function formatDay(day: string, locale: string, dateStyle: 'medium' | 'long' = 'medium'): string {
  return new Date(`${day}T00:00:00Z`).toLocaleDateString(locale, { dateStyle, timeZone: 'UTC' });
}
