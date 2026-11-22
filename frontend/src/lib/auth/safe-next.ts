/**
 * Function: safeNext
 *
 * Pure and free of server dependencies: used by the BFF, the access pages and the login form.
 *
 * Safe `next`: only a relative path on the same host. Control characters/spaces and `\` are rejected (the WHATWG parser
 * strips TAB/LF/CR and treats `\` as `/`) and the origin is revalidated after parsing. Results that start with
 * `//` after collapsing dot-segments (`/.//evil.com`) are also rejected.
 *
 * Parameters:
 *
 *    raw - Raw value of the `next` parameter.
 *
 * Returns:
 *
 *    Internal path + query + hash, or `/` if the value is null or unsafe.
 */
export function safeNext(raw: string | null): string {
  if (!raw || !raw.startsWith('/') || raw.startsWith('//') || /[\x00-\x20\\]/.test(raw)) return '/';
  try {
    const u = new URL(raw, 'http://x');
    if (u.origin !== 'http://x') return '/';
    const out = u.pathname + u.search + u.hash;
    // The parser collapses dot-segments but keeps empty ones: `/.//evil.com` -> `//evil.com` (protocol-relative).
    if (!u.pathname.startsWith('/') || u.pathname.startsWith('//') || out.startsWith('//') || out.startsWith('/\\')) return '/';
    return out;
  } catch {
    return '/';
  }
}
