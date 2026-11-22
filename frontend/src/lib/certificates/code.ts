/**
 * File: certificates/code.ts
 *
 * Códigos de verificación de certificados y sus rutas públicas.
 */

/**
 * Constant: ALPHABET
 *
 * Alfabeto de los códigos de verificación (sin I, L, O ni U), como el del servidor.
 */
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const LENGTH = 12;

/**
 * Function: normalizeCode
 *
 * Lo escrito llevado al formato `XXXX-XXXX-XXXX`, con el mismo criterio que el servidor: mayúsculas, sin espacios ni guiones y con las
 * letras que se confunden ya cambiadas (O→0, I y L→1). `null` si no puede ser un código (el servidor lo daría por inexistente).
 *
 * Parameters:
 *
 *    typed - Lo que escribió la persona.
 */
export function normalizeCode(typed: string): string | null {
  const n = typed.toUpperCase().replace(/[\s-]+/g, '').replace(/O/g, '0').replace(/[IL]/g, '1');
  if (n.length !== LENGTH || [...n].some((c) => !ALPHABET.includes(c))) return null;
  return `${n.slice(0, 4)}-${n.slice(4, 8)}-${n.slice(8)}`;
}

/**
 * Function: verifyHref
 *
 * Página pública de verificación de un código.
 */
export const verifyHref = (code: string) => `/verificar/${encodeURIComponent(code)}`;
/**
 * Function: publicPdfHref
 *
 * PDF de un certificado vigente por código: sin sesión, en la institución del host.
 */
export const publicPdfHref = (code: string) => `/api/public/certificates/${encodeURIComponent(code)}/pdf`;

/**
 * Function: isVerificationPath
 *
 * ¿Es la verificación pública (`/verificar` o `/verificar/<código>`, con o sin consulta)? Ruta tal como la pide el navegador
 * (`x-pathname`). Esas páginas funcionan aunque la institución esté suspendida (spec frente C §10): no pasan por la puerta del tenant.
 */
export function isVerificationPath(pathname: string): boolean {
  const path = pathname.split(/[?#]/, 1)[0] ?? '';
  return path === '/verificar' || path.startsWith('/verificar/');
}
