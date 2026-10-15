/** ¿Zona IANA que entiende Intl? Vale en servidor y en cliente. */
export function isValidZone(zone: string): boolean {
  if (!zone) return false;
  try { new Intl.DateTimeFormat('en', { timeZone: zone }); return true; } catch { return false; }
}
