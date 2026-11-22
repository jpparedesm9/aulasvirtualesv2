/**
 * File: calendar/zoned.ts
 *
 * Conversión entre horas de pared y instantes UTC en una zona IANA, sin librerías.
 */

/**
 * Function: zonedLocalToIso
 *
 * Instante UTC de una hora de pared («2026-11-03T10:00») en una zona IANA, sin librerías: se parte de la hora como si fuera UTC, se mide el
 *  desfase real de la zona en ese instante y se corrige; dos pasadas cubren los cambios de horario (en la hora ambigua se elige el segundo desfase, el de después del cambio: las 02:30 de Madrid
 *  del día en que se retrasa la hora dan 01:30Z, CET).
 *
 * Parameters:
 *
 *    local - Hora de pared `yyyy-mm-ddThh:mm`.
 *    zone  - Zona IANA.
 *
 * Returns:
 *
 *    El instante en ISO-8601 UTC, o `null` si el texto no es una fecha y hora reales.
 */
export function zonedLocalToIso(local: string, zone: string): string | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})$/.exec(local);
  if (!m) return null;
  const [y, mo, d, h, mi] = m.slice(1).map(Number) as [number, number, number, number, number];
  const asUtc = Date.UTC(y, mo - 1, d, h, mi);
  if (Number.isNaN(asUtc) || new Date(asUtc).getUTCMonth() !== mo - 1 || new Date(asUtc).getUTCDate() !== d) return null;
  let guess = asUtc;
  for (let i = 0; i < 2; i++) guess = asUtc - offsetMs(zone, guess);
  return new Date(guess).toISOString();
}

/**
 * Function: offsetMs
 *
 * Desfase (ms) de la zona respecto a UTC en el instante dado, leyendo las componentes de la hora local con Intl.
 */
function offsetMs(zone: string, at: number): number {
  const parts = new Intl.DateTimeFormat('en-US', { timeZone: zone, hourCycle: 'h23', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit' }).formatToParts(new Date(at));
  const get = (t: string) => Number(parts.find((p) => p.type === t)?.value);
  const wall = Date.UTC(get('year'), get('month') - 1, get('day'), get('hour') === 24 ? 0 : get('hour'), get('minute'), get('second'));
  return wall - Math.floor(at / 1000) * 1000;
}

/**
 * Function: isoToZonedLocal
 *
 * Hora de pared («2026-11-03T10:00») de un instante en una zona IANA; el valor de un campo `datetime-local`.
 */
export function isoToZonedLocal(iso: string, zone: string): string {
  const at = new Date(iso).getTime();
  const wall = new Date(at + offsetMs(zone, at));
  const p = (n: number) => String(n).padStart(2, '0');
  return `${wall.getUTCFullYear()}-${p(wall.getUTCMonth() + 1)}-${p(wall.getUTCDate())}T${p(wall.getUTCHours())}:${p(wall.getUTCMinutes())}`;
}

/**
 * Function: zoneOffsetLabel
 *
 * Etiqueta corta del desfase de la zona en ese instante («GMT-5»).
 */
export function zoneOffsetLabel(zone: string, at: Date, locale: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, timeZoneName: 'shortOffset' }).formatToParts(at).find((p) => p.type === 'timeZoneName')?.value ?? zone;
}
