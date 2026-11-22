/**
 * Function: decodeJwtExp
 *
 * Lee `exp` del payload de un JWT sin verificar la firma (solo para decidir redirecciones; la autoridad es el backend).
 *
 * Parameters:
 *
 *    token - JWT compacto.
 *
 * Returns:
 *
 *    `exp` en segundos Unix, o `null` si el token está mal formado o no trae `exp` numérico.
 */
export function decodeJwtExp(token: string): number | null {
  const parts = token.split('.');
  if (parts.length < 2) return null;
  try {
    const b64 = parts[1]!.replace(/-/g, '+').replace(/_/g, '/');
    const padded = b64 + '='.repeat((4 - (b64.length % 4)) % 4);
    const json = JSON.parse(atob(padded)) as { exp?: unknown };
    return typeof json.exp === 'number' ? json.exp : null;
  } catch {
    return null;
  }
}

/**
 * Function: isExpired
 *
 * ¿El token caducó? Un token ilegible o sin `exp` cuenta como caducado.
 *
 * Parameters:
 *
 *    token       - JWT compacto.
 *    skewSeconds - Margen en segundos que se resta a `exp` antes de comparar (por defecto 0).
 *
 * Returns:
 *
 *    `true` si `exp - skew` ya pasó o no se puede leer.
 */
export function isExpired(token: string, skewSeconds = 0): boolean {
  const exp = decodeJwtExp(token);
  if (exp === null) return true;
  return exp - skewSeconds <= Math.floor(Date.now() / 1000);
}
