/**
 * Function: decodeJwtExp
 *
 * Reads `exp` from the payload of a JWT without verifying the signature (only to decide redirects; the authority is the backend).
 *
 * Parameters:
 *
 *    token - Compact JWT.
 *
 * Returns:
 *
 *    `exp` in Unix seconds, or `null` if the token is malformed or carries no numeric `exp`.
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
 * Has the token expired? An unreadable token or one without `exp` counts as expired.
 *
 * Parameters:
 *
 *    token       - Compact JWT.
 *    skewSeconds - Margin in seconds subtracted from `exp` before comparing (default 0).
 *
 * Returns:
 *
 *    `true` if `exp - skew` has already passed or it cannot be read.
 */
export function isExpired(token: string, skewSeconds = 0): boolean {
  const exp = decodeJwtExp(token);
  if (exp === null) return true;
  return exp - skewSeconds <= Math.floor(Date.now() / 1000);
}
