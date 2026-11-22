/**
 * File: calendar/zoned.ts
 *
 * Conversion between wall-clock times and UTC instants in an IANA zone, without libraries.
 */

/**
 * Function: zonedLocalToIso
 *
 * UTC instant of a wall-clock time («2026-11-03T10:00») in an IANA zone, without libraries: the time is taken as if it were UTC, the zone's
 *  real offset at that instant is measured and corrected; two passes cover daylight-saving changes (in the ambiguous hour the second offset is chosen, the one after the change: 02:30 in Madrid
 *  on the day the clock goes back gives 01:30Z, CET).
 *
 * Parameters:
 *
 *    local - Wall-clock time `yyyy-mm-ddThh:mm`.
 *    zone  - IANA zone.
 *
 * Returns:
 *
 *    The instant in ISO-8601 UTC, or `null` if the text is not a real date and time.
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
 * Offset (ms) of the zone from UTC at the given instant, reading the local-time components with Intl.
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
 * Wall-clock time («2026-11-03T10:00») of an instant in an IANA zone; the value of a `datetime-local` field.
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
 * Short label of the zone's offset at that instant («GMT-5»).
 */
export function zoneOffsetLabel(zone: string, at: Date, locale: string): string {
  return new Intl.DateTimeFormat(locale, { timeZone: zone, timeZoneName: 'shortOffset' }).formatToParts(at).find((p) => p.type === 'timeZoneName')?.value ?? zone;
}
