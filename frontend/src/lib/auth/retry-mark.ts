// Marcas en la URL de `next` para cortar bucles de redirección del flujo de sesión. Puro: lo usan el proxy, el BFF y `requireSession`.
//  - `r=1` (retry): ya volvimos de un refresh rechazado por TOKEN_INVALID (puede que un refresh paralelo haya dejado cookies nuevas).
//    Si sigue sin haber `av_at` válido, o /me da 401, se cierra la sesión por /bff/auth/logout en vez de refrescar otra vez.
//  - `b=1` (bounce): primer rebote same-site porque `av_rt` (SameSite=Strict) no llegó en una navegación iniciada desde otro sitio.
//    Si en el segundo intento sigue sin cookie, se va a /login.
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

/** `/a?x=1` -> `/a?x=1&r=1` (conserva la query y el hash existentes). `path` debe ser un destino ya validado con `safeNext`. */
export function markRetry(path: string): string { return mark(path, 'r'); }
export function hasRetryMark(path: string): boolean { return has(path, 'r'); }
export function stripRetryMark(path: string): string { return strip(path, ['r']); }

/** `/a?x=1` -> `/a?x=1&b=1`. */
export function markBounce(path: string): string { return mark(path, 'b'); }
export function hasBounceMark(path: string): boolean { return has(path, 'b'); }
export function stripBounceMark(path: string): string { return strip(path, ['b']); }

/** Quita ambas marcas (`r` y `b`): destino limpio para el usuario. */
export function stripMarks(path: string): string { return strip(path, ['r', 'b']); }
