/**
 * Function: formatDay
 *
 * Un día `yyyy-MM-dd` del servidor como fecha de calendario: sin conversión de zona (es el día impreso en el certificado).
 */
export function formatDay(day: string, locale: string, dateStyle: 'medium' | 'long' = 'medium'): string {
  return new Date(`${day}T00:00:00Z`).toLocaleDateString(locale, { dateStyle, timeZone: 'UTC' });
}
