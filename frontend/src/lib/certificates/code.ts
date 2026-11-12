/** Alfabeto de los códigos de verificación (sin I, L, O ni U), como el del servidor. */
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const LENGTH = 12;

/**
 * Lo escrito llevado al formato `XXXX-XXXX-XXXX`, con el mismo criterio que el servidor: mayúsculas, sin espacios ni guiones y con las
 * letras que se confunden ya cambiadas (O→0, I y L→1). `null` si no puede ser un código (el servidor lo daría por inexistente).
 */
export function normalizeCode(typed: string): string | null {
  const n = typed.toUpperCase().replace(/[\s-]+/g, '').replace(/O/g, '0').replace(/[IL]/g, '1');
  if (n.length !== LENGTH || [...n].some((c) => !ALPHABET.includes(c))) return null;
  return `${n.slice(0, 4)}-${n.slice(4, 8)}-${n.slice(8)}`;
}

/** Página pública de verificación de un código. */
export const verifyHref = (code: string) => `/verificar/${encodeURIComponent(code)}`;
/** PDF de un certificado vigente por código: sin sesión, en la institución del host. */
export const publicPdfHref = (code: string) => `/api/public/certificates/${encodeURIComponent(code)}/pdf`;
