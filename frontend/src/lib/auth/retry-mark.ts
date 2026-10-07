// Marca `r=1` en la URL a la que vuelve GET /bff/auth/refresh: si tras refrescar `/me` sigue dando 401 (usuario suspendido o borrado)
// el servidor lo detecta y cierra la sesión en vez de volver a refrescar (bucle de redirecciones). Puro: lo usan el BFF y `requireSession`.
const BASE = 'http://x';

/** `/a?x=1` -> `/a?x=1&r=1` (conserva la query y el hash existentes). `path` debe ser un destino ya validado con `safeNext`. */
export function markRetry(path: string): string {
  const u = new URL(path, BASE);
  u.searchParams.set('r', '1');
  return u.pathname + u.search + u.hash;
}

export function hasRetryMark(path: string): boolean {
  try { return new URL(path, BASE).searchParams.get('r') === '1'; } catch { return false; }
}

export function stripRetryMark(path: string): string {
  try {
    const u = new URL(path, BASE);
    u.searchParams.delete('r');
    return u.pathname + u.search + u.hash;
  } catch { return '/'; }
}
