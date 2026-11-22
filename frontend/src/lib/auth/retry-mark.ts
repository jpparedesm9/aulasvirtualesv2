/**
 * File: retry-mark.ts
 *
 * Marcas en la URL de `next` para cortar bucles de redirección del flujo de sesión. Puro: lo usan el proxy, el BFF y `requireSession`.
 *
 * About:
 *
 *  - `r=1` (retry): ya volvimos de un refresh rechazado por TOKEN_INVALID (puede que un refresh paralelo haya dejado cookies nuevas).
 *    Si sigue sin haber `av_at` válido, o /me da 401, se cierra la sesión por /bff/auth/logout en vez de refrescar otra vez.
 *  - `b=1` (bounce): primer rebote same-site porque `av_rt` (SameSite=Strict) no llegó en una navegación iniciada desde otro sitio.
 *    Si en el segundo intento sigue sin cookie, se va a /login.
 */

/**
 * Constant: BASE
 *
 * Origen ficticio para poder analizar rutas relativas con `URL`; nunca sale en el resultado.
 */
const BASE = 'http://x';

function mark(path: string, key: 'r' | 'b'): string {
  const u = new URL(path, BASE);
  u.searchParams.set(key, '1');
  return u.pathname + u.search + u.hash;
}

function has(path: string, key: 'r' | 'b'): boolean {
  try { return new URL(path, BASE).searchParams.get(key) === '1'; } catch { return false; }
}

function strip(path: string, keys: ('r' | 'b')[]): string {
  try {
    const u = new URL(path, BASE);
    for (const k of keys) u.searchParams.delete(k);
    return u.pathname + u.search + u.hash;
  } catch { return '/'; }
}

/**
 * Function: markRetry
 *
 * `/a?x=1` -> `/a?x=1&r=1` (conserva la query y el hash existentes). `path` debe ser un destino ya validado con <safeNext>.
 */
export function markRetry(path: string): string { return mark(path, 'r'); }
/**
 * Function: hasRetryMark
 *
 * ¿La ruta lleva `r=1`? Una ruta ilegible da `false`.
 */
export function hasRetryMark(path: string): boolean { return has(path, 'r'); }
/**
 * Function: stripRetryMark
 *
 * Quita `r`; una ruta ilegible devuelve `/`.
 */
export function stripRetryMark(path: string): string { return strip(path, ['r']); }

/**
 * Function: markBounce
 *
 * `/a?x=1` -> `/a?x=1&b=1`.
 */
export function markBounce(path: string): string { return mark(path, 'b'); }
/**
 * Function: hasBounceMark
 *
 * ¿La ruta lleva `b=1`?
 */
export function hasBounceMark(path: string): boolean { return has(path, 'b'); }
/**
 * Function: stripBounceMark
 *
 * Quita `b`.
 */
export function stripBounceMark(path: string): string { return strip(path, ['b']); }

/**
 * Function: stripMarks
 *
 * Quita ambas marcas (`r` y `b`): destino limpio para el usuario.
 */
export function stripMarks(path: string): string { return strip(path, ['r', 'b']); }
