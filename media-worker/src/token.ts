/**
 * Token de reproducción: `sig = HMAC-SHA256(secret, "v1\n" + key + "\n" + exp)` en hex minúsculas, `exp` en segundos epoch.
 * El backend (`EdgeUrlSigner`) firma con la misma fórmula; el vector compartido vive en las pruebas de ambos.
 */
export const KEY_PATTERN = /^t\/[0-9a-f-]{36}\/prv\/\d{4}\/[0-9a-f-]{36}$/;

const encoder = new TextEncoder();

function toHex(bytes: ArrayBuffer): string {
  return Array.from(new Uint8Array(bytes), (b) => b.toString(16).padStart(2, '0')).join('');
}

export async function sign(secret: string, key: string, exp: number): Promise<string> {
  const cryptoKey = await crypto.subtle.importKey('raw', encoder.encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return toHex(await crypto.subtle.sign('HMAC', cryptoKey, encoder.encode(`v1\n${key}\n${exp}`)));
}

/** Comparación sin atajo por longitud ni por primer carácter distinto: recorre siempre la cadena entera. */
export function timingSafeEqualHex(a: string, b: string): boolean {
  const n = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < n; i++) diff |= (a.charCodeAt(i) || 0) ^ (b.charCodeAt(i) || 0);
  return diff === 0;
}

export async function verify(secret: string, key: string, exp: number, sig: string, nowSeconds: number): Promise<'ok' | 'expired' | 'invalid'> {
  if (nowSeconds >= exp) return 'expired';
  return timingSafeEqualHex(await sign(secret, key, exp), sig) ? 'ok' : 'invalid';
}
