/**
 * Function: toIsoOrNull
 *
 * `<input type="datetime-local">` (local time, no zone) ⇄ backend ISO instant. This direction converts local time to ISO UTC.
 *
 * Returns:
 *
 *    The ISO, or `null` if the value is empty or not a date.
 */
export function toIsoOrNull(local: string): string | null {
  if (!local) return null;
  const d = new Date(local);
  return Number.isNaN(d.getTime()) ? null : d.toISOString();
}

/**
 * Function: toLocalInput
 *
 * ISO instant → `YYYY-MM-DDTHH:mm` value in local time for a `datetime-local`; `''` if null or invalid.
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
 * Human-readable size in B, KB, MB or GB (base 1024); `—` if null.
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
 * "5 minutes ago" / "now" in the active language, without dependencies. Uses days, hours and minutes (`numeric: 'auto'`); below one
 * minute, "now" (or its equivalent in the language).
 *
 * Parameters:
 *
 *    iso    - ISO instant.
 *    locale - Language code for `Intl.RelativeTimeFormat`.
 */
export function relativeTime(iso: string, locale: string): string {
  const seconds = Math.round((new Date(iso).getTime() - Date.now()) / 1000);
  const rtf = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' });
  for (const [unit, size] of RELATIVE_UNITS) if (Math.abs(seconds) >= size) return rtf.format(Math.trunc(seconds / size), unit);
  return rtf.format(0, 'second');
}
