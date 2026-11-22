/**
 * File: certificates/code.ts
 *
 * Certificate verification codes and their public routes.
 */

/**
 * Constant: ALPHABET
 *
 * Alphabet of the verification codes (without I, L, O or U), like the server's.
 */
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const LENGTH = 12;

/**
 * Function: normalizeCode
 *
 * What was typed, brought to the `XXXX-XXXX-XXXX` format, with the same criterion as the server: uppercase, without spaces or hyphens and with
 * the easily confused letters already swapped (O→0, I and L→1). `null` if it cannot be a code (the server would treat it as nonexistent).
 *
 * Parameters:
 *
 *    typed - What the person typed.
 */
export function normalizeCode(typed: string): string | null {
  const n = typed.toUpperCase().replace(/[\s-]+/g, '').replace(/O/g, '0').replace(/[IL]/g, '1');
  if (n.length !== LENGTH || [...n].some((c) => !ALPHABET.includes(c))) return null;
  return `${n.slice(0, 4)}-${n.slice(4, 8)}-${n.slice(8)}`;
}

/**
 * Function: verifyHref
 *
 * Public verification page of a code.
 */
export const verifyHref = (code: string) => `/verificar/${encodeURIComponent(code)}`;
/**
 * Function: publicPdfHref
 *
 * PDF of a current certificate by code: without a session, in the host's institution.
 */
export const publicPdfHref = (code: string) => `/api/public/certificates/${encodeURIComponent(code)}/pdf`;

/**
 * Function: isVerificationPath
 *
 * Is it the public verification (`/verificar` or `/verificar/<code>`, with or without a query)? Path as the browser requests it
 * (`x-pathname`). Those pages work even if the institution is suspended (spec frente C §10): they do not go through the tenant gate.
 */
export function isVerificationPath(pathname: string): boolean {
  const path = pathname.split(/[?#]/, 1)[0] ?? '';
  return path === '/verificar' || path.startsWith('/verificar/');
}
