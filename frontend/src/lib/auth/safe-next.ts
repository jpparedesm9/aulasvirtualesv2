/**
 * Function: safeNext
 *
 * Puro y sin dependencias de servidor: lo usan el BFF, las páginas de acceso y el formulario de login.
 *
 * `next` seguro: solo ruta relativa del mismo host. Se rechazan controles/espacios y `\` (el parser WHATWG
 * elimina TAB/LF/CR y trata `\` como `/`) y se revalida el origen tras parsear. También se rechazan los resultados que empiezan por
 * `//` tras colapsar dot-segments (`/.//evil.com`).
 *
 * Parameters:
 *
 *    raw - Valor crudo del parámetro `next`.
 *
 * Returns:
 *
 *    Ruta + query + hash internos, o `/` si el valor es nulo o inseguro.
 */
export function safeNext(raw: string | null): string {
  if (!raw || !raw.startsWith('/') || raw.startsWith('//') || /[\x00-\x20\\]/.test(raw)) return '/';
  try {
    const u = new URL(raw, 'http://x');
    if (u.origin !== 'http://x') return '/';
    const out = u.pathname + u.search + u.hash;
    // El parser colapsa los dot-segments pero conserva los vacíos: `/.//evil.com` -> `//evil.com` (protocol-relative).
    if (!u.pathname.startsWith('/') || u.pathname.startsWith('//') || out.startsWith('//') || out.startsWith('/\\')) return '/';
    return out;
  } catch {
    return '/';
  }
}
