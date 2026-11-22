/**
 * Function: toIsoOrNull
 *
 * `<input type="datetime-local">` (hora local, sin zona) ⇄ instante ISO del backend. Esta dirección convierte la hora local a ISO UTC.
 *
 * Returns:
 *
 *    El ISO, o `null` si el valor está vacío o no es una fecha.
 */
export function toIsoOrNull(local: string): string | null {
  if (!local) return null;
  const d = new Date(local);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/**
 * Function: toLocalInput
 *
 * Instante ISO → valor `YYYY-MM-DDTHH:mm` en hora local para un `datetime-local`; `''` si es nulo o inválido.
 */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return '';
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}T${p(d.getHours())}:${p(d.getMinutes())}`;
}

/**
 * Function: formatBytes
 *
 * Tamaño legible en B, KB, MB o GB (base 1024); `—` si es nulo.
 */
export function formatBytes(n: number | null | undefined): string {
  if (n == null) return '—';
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${(n / 1024).toFixed(1)} KB`;
  if (n < 1024 * 1024 * 1024) return `${(n / (1024 * 1024)).toFixed(1)} MB`;
  return `${(n / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

const RELATIVE_UNITS: [Intl.RelativeTimeFormatUnit, number][] = [['day', 86_400], ['hour', 3_600], ['minute', 60]];

/**
 * Function: relativeTime
 *
 * «hace 5 minutos» / «ahora» en el idioma activo, sin dependencias. Usa días, horas y minutos (`numeric: 'auto'`); por debajo de un
 * minuto, «ahora» (o su equivalente en el idioma).
 *
 * Parameters:
 *
 *    iso    - Instante ISO.
 *    locale - Código de idioma para `Intl.RelativeTimeFormat`.
 */
export function relativeTime(iso: string, locale: string): string {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  for (const [unit, size] of RELATIVE_UNITS) if (Math.abs(seconds) >= size) return rtf.format(Math.trunc(seconds / size), unit);
  return rtf.format(0, 'second');
}
