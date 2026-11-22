/**
 * Function: isValidZone
 *
 * ¿Zona IANA que entiende Intl? Vale en servidor y en cliente. Una cadena vacía no es válida.
 */
export function isValidZone(zone: string): boolean {
  if (!zone) return false;
  try { new Intl.DateTimeFormat('en', { timeZone: zone }); return true; } catch { return false; }
}

/**
 * Constant: FIXED_ZONES
 *
 * Respaldo si el navegador no lista sus zonas (`Intl.supportedValuesOf`): las de América y Europa, y UTC.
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
 * Zonas del selector: primero las dadas (la del usuario y la elegida), después las del navegador (o las fijas) y siempre UTC, sin repetir.
 *
 * Parameters:
 *
 *    first - Zonas que deben ir al principio; las vacías se ignoran.
 */
export function zoneOptions(first: readonly string[]): string[] {
  const supported = typeof Intl.supportedValuesOf === 'function' ? Intl.supportedValuesOf('timeZone') : FIXED_ZONES;
  return [...new Set([...first.filter(Boolean), ...supported, 'UTC'])];
}
