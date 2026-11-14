/**
 * El token del contenido, en la ruta (`/p/<token>/<ruta>`, `/player/<token>`). Lo firma el backend (`ContentTokens`); el vector compartido
 * vive en las pruebas de ambos (`sharedVectorWithTheWorker` / `sharedVectorWithTheBackend`).
 *
 * ```
 * token = "v1." + tenantId + "." + packageId + "." + userId + "." + base64url(origen, sin relleno) + "." + exp + "." + hex(sig)
 * sig   = HMAC-SHA256(clave, "v1\n" + tenantId + "/" + packageId + "\n" + userId + "\n" + origen + "\n" + exp)
 * ```
 *
 * Acepta exactamente lo que acepta el backend: UUID canónicos (minúsculas), base64url sin relleno y en su escritura canónica, UTF-8
 * válido, `exp` en decimal sin ceros a la izquierda (hasta 18 cifras), firma en hex minúsculas comparada en tiempo constante, y vale
 * mientras `ahora < exp`.
 */
export interface Claims { tenantId: string; packageId: string; userId: string; origin: string; exp: number }

/** Lo que el token dice, con la forma ya comprobada (aún sin la firma). */
export interface ParsedToken { claims: Claims; expDigits: string; sig: string }

/** Los caracteres de un token: los de base64url, `.` y `-`. Otro carácter en el segmento del token es 400. */
export const TOKEN_CHARS = /^[A-Za-z0-9._-]+$/;

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const EXP = /^(0|[1-9][0-9]{0,17})$/;
const SIG = /^[0-9a-f]{64}$/;
const B64URL = /^[A-Za-z0-9_-]+$/;
/**
 * El origen que firma el backend (`AulaOrigin`): esquema, host en minúsculas y puerto opcional. `verify` no lo exige (acepta lo mismo
 * que el backend); el manejador sí, antes de ponerlo en `frame-ancestors`.
 */
export const ORIGIN = /^https?:\/\/[a-z0-9.-]+(:[0-9]{1,5})?$/;

const encoder = new TextEncoder();
const strictUtf8 = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });   // como Java: un BOM inicial se conserva

export function base64url(bytes: Uint8Array): string {
  let bin = '';
  for (const b of bytes) bin += String.fromCharCode(b);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function fromBase64url(s: string): Uint8Array | null {
  if (s.length % 4 === 1) return null;
  try {
    const bin = atob(s.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (s.length % 4)) % 4));
    return Uint8Array.from(bin, (c) => c.charCodeAt(0));
  } catch {
    return null;
  }
}

function toHex(bytes: ArrayBuffer): string {
  return Array.from(new Uint8Array(bytes), (b) => b.toString(16).padStart(2, '0')).join('');
}

async function hmacHex(secret: string, message: string): Promise<string> {
  const key = await crypto.subtle.importKey('raw', encoder.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return toHex(await crypto.subtle.sign('HMAC', key, encoder.encode(message)));
}

function message(tenantId: string, packageId: string, userId: string, origin: string, exp: string): string {
  return `v1\n${tenantId}/${packageId}\n${userId}\n${origin}\n${exp}`;
}

/** Lo que firma el backend (para las pruebas y el vector compartido). */
export async function sign(secret: string, tenantId: string, packageId: string, userId: string, origin: string, exp: number): Promise<string> {
  const sig = await hmacHex(secret, message(tenantId, packageId, userId, origin, String(exp)));
  return `v1.${tenantId}.${packageId}.${userId}.${base64url(encoder.encode(origin))}.${exp}.${sig}`;
}

/** Comparación sin atajo por longitud ni por primer carácter distinto: recorre siempre la cadena entera. */
export function timingSafeEqualHex(a: string, b: string): boolean {
  const n = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < n; i++) diff |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  return diff === 0;
}

/** La forma del token, sin la firma; `null` si algún campo no tiene su forma exacta (400). */
export function parse(token: string): ParsedToken | null {
  if (!TOKEN_CHARS.test(token)) return null;
  const p = token.split('.');
  if (p.length !== 7 || p[0] !== 'v1') return null;
  const [, tenantId, packageId, userId, encodedOrigin, expDigits, sig] = p as [string, string, string, string, string, string, string];
  if (!UUID.test(tenantId) || !UUID.test(packageId) || !UUID.test(userId)) return null;
  if (!B64URL.test(encodedOrigin) || !EXP.test(expDigits) || !SIG.test(sig)) return null;
  const bytes = fromBase64url(encodedOrigin);
  if (!bytes) return null;
  let origin: string;
  try {
    origin = strictUtf8.decode(bytes);
  } catch {
    return null;
  }
  // Una sola escritura válida por token: el segmento tiene que ser la base64url canónica de esos bytes (bits de cola a cero).
  if (base64url(bytes) !== encodedOrigin) return null;
  return { claims: { tenantId, packageId, userId, origin, exp: Number(expDigits) }, expDigits, sig };
}

/** ¿Cuadra la firma y no caducó? Con la forma ya comprobada por {@link parse}. */
export async function check(secret: string, t: ParsedToken, nowSeconds: number): Promise<boolean> {
  if (!secret.trim()) return false;
  const { tenantId, packageId, userId, origin } = t.claims;
  const expected = await hmacHex(secret, message(tenantId, packageId, userId, origin, t.expDigits));
  if (!timingSafeEqualHex(expected, t.sig)) return false;
  return BigInt(nowSeconds) < BigInt(t.expDigits);
}

/** Las afirmaciones si el token tiene su forma exacta, la firma cuadra y no caducó; si no, `null`. */
export async function verify(secret: string, token: string, nowSeconds: number): Promise<Claims | null> {
  const t = parse(token);
  return t && (await check(secret, t, nowSeconds)) ? t.claims : null;
}
