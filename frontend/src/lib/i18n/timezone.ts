/**
 * Function: isValidZone
 *
 * Is it an IANA zone that Intl understands? Valid on server and client. An empty string is not valid.
 */
export function isValidZone(zone: string): boolean {
  if (!zone) return false;
  try { new Intl.DateTimeFormat('en', { timeZone: zone }); return true; } catch { return false; }
}

/**
 * Constant: FIXED_ZONES
 *
 * Fallback if the browser does not list its zones (`Intl.supportedValuesOf`): those of the Americas and Europe, and UTC.
 */
export const FIXED_ZONES: readonly string[] = [
  'America/Anchorage', 'America/Argentina/Buenos_Aires', 'America/Asuncion', 'America/Bogota', 'America/Caracas', 'America/Chicago',
  'America/Costa_Rica', 'America/Denver', 'America/El_Salvador', 'America/Guatemala', 'America/Guayaquil', 'America/Halifax', 'America/Havana',
  'America/La_Paz', 'America/Lima', 'America/Los_Angeles', 'America/Managua', 'America/Mexico_City', 'America/Montevideo', 'America/New_York',
  'America/Panama', 'America/Phoenix', 'America/Puerto_Rico', 'America/Santiago', 'America/Santo_Domingo', 'America/Sao_Paulo',
  'America/St_Johns', 'America/Tegucigalpa', 'America/Toronto', 'America/Vancouver', 'Atlantic/Azores', 'Atlantic/Canary', 'Europe/Amsterdam',
  'Europe/Athens', 'Europe/Belgrade', 'Europe/Berlin', 'Europe/Brussels', 'Europe/Bucharest', 'Europe/Budapest', 'Europe/Dublin',
  'Europe/Helsinki', 'Europe/Istanbul', 'Europe/Kyiv', 'Europe/Lisbon', 'Europe/London', 'Europe/Madrid', 'Europe/Moscow', 'Europe/Oslo',
  'Europe/Paris', 'Europe/Prague', 'Europe/Rome', 'Europe/Stockholm', 'Europe/Vienna', 'Europe/Warsaw', 'Europe/Zurich', 'UTC',
];

/**
 * Function: zoneOptions
 *
 * Zones of the selector: first the given ones (the user's and the chosen one), then those of the browser (or the fixed ones) and always UTC, without repeats.
 *
 * Parameters:
 *
 *    first - Zones that must go first; empty ones are ignored.
 */
export function zoneOptions(first: readonly string[]): string[] {
  const supported = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : FIXED_ZONES;
  return [...new Set([...first.filter(Boolean), ...supported, 'UTC'])];
}
