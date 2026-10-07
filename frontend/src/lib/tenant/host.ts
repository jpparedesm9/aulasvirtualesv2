/** Normaliza un valor de Host: minúsculas, sin puerto, sin punto final; IPv6 entre corchetes → literal. */
export function normalizeHost(raw: string | null | undefined): string {
  if (!raw) return '';
  let h = raw.split(',')[0]!.trim().toLowerCase();
  if (h.startsWith('[')) {
    const end = h.indexOf(']');
    return end > 0 ? h.slice(1, end) : '';
  }
  const colon = h.indexOf(':');
  if (colon >= 0) h = h.slice(0, colon);
  while (h.endsWith('.')) h = h.slice(0, -1);
  return h;
}

export function isPlatformHost(host: string, baseDomain: string): boolean {
  const base = baseDomain.toLowerCase();
  return host === base || host === `www.${base}` || host === 'localhost' || host === '127.0.0.1' || host === '::1';
}
