'use client';
import { useEffect } from 'react';

/**
 * File: client.ts
 *
 * Renovación de sesión en el navegador: refresh único por pestaña y entre pestañas, refresco proactivo antes de que caduque el
 * access token y redirección a /login. Módulo client-safe: no importar `server-only` ni nada que lea secretos.
 *
 * See Also:
 *
 *    <apiFetch>, <proxy>
 */

/**
 * Variable: inflight
 *
 * Refresh en vuelo de esta pestaña (single-flight); se vacía al terminar.
 */
let inflight: Promise<boolean> | null = null;

/**
 * Constant: LOCK_NAME
 *
 * Nombre del Web Lock compartido entre pestañas del mismo origen.
 */
const LOCK_NAME = 'av-refresh';
/** Si al entrar en el lock el access ya dura más que esto, otra pestaña acaba de refrescar: no se rota de nuevo. */
const FRESH_SECONDS = 120;
/** Un fetch colgado dentro del lock lo retendría para todas las pestañas: se aborta a los 10 s. */
const LOCK_FETCH_TIMEOUT_MS = 10_000;

/**
 * Function: postRefresh
 *
 * `POST /bff/auth/refresh` (el BFF rota el refresh token y reescribe las cookies).
 *
 * Returns:
 *
 *    `true` si el BFF respondió ok; `false` en cualquier fallo (incluido el timeout de 10 s).
 */
async function postRefresh(): Promise<boolean> {
  return fetch('/bff/auth/refresh', { method: 'POST', headers: { 'content-type': 'application/json' }, credentials: 'same-origin', signal: AbortSignal.timeout(LOCK_FETCH_TIMEOUT_MS) })
    .then((r) => r.ok)
    .catch(() => false);
}

/**
 * Function: alreadyFresh
 *
 * ¿Otra pestaña ya renovó el access? (cookie compartida: /bff/auth/session refleja el último refresh).
 *
 * Returns:
 *
 *    `true` si hay sesión y `exp` supera ahora + `FRESH_SECONDS`; `false` en cualquier otro caso o error.
 */
async function alreadyFresh(): Promise<boolean> {
  try {
    const res = await fetch('/bff/auth/session', { credentials: 'same-origin', cache: 'no-store', signal: AbortSignal.timeout(LOCK_FETCH_TIMEOUT_MS) });
    if (!res.ok) return false;
    const s = (await res.json()) as { authenticated?: boolean; exp?: number | null };
    return Boolean(s.authenticated && s.exp && s.exp > Date.now() / 1000 + FRESH_SECONDS);
  } catch {
    return false;
  }
}

/**
 * Function: refreshOnce
 *
 * Un único refresh en vuelo por pestaña (promesa compartida) y, entre pestañas, serializado con Web Locks: el backend revoca
 * la familia de refresh tokens ante reutilización (fuera de la ventana de gracia del backend), así que dos pestañas con la misma
 * cookie no deben rotar a la vez. Dentro del lock, si otra pestaña ya renovó (exp > ahora + 120 s) se omite el POST. Sin `navigator.locks`
 * (navegadores antiguos, jsdom) solo rige el single-flight de la pestaña.
 *
 * Returns:
 *
 *    Promesa que resuelve `true` si la sesión quedó renovada y `false` si no (nunca rechaza).
 */
export function refreshOnce(): Promise<boolean> {
  if (!inflight) {
    const locks = typeof navigator !== 'undefined' ? navigator.locks : undefined;
    const run: Promise<boolean> = locks
      ? Promise.resolve(locks.request(LOCK_NAME, async () => { if (await alreadyFresh()) return true; return postRefresh(); }))
      : postRefresh();
    const p = run.catch(() => false).finally(() => { inflight = null; });
    inflight = p;
    return p;
  }
  return inflight;
}

/**
 * Function: __resetRefreshForTests
 *
 * Solo para tests: descarta el refresh en vuelo.
 */
export function __resetRefreshForTests(): void { inflight = null; }

/**
 * Function: redirectToLogin
 *
 * Lleva a `/login?next=<ruta actual>` con navegación completa.
 */
export function redirectToLogin(): void {
  const next = encodeURIComponent(location.pathname + location.search);
  // Navegación completa a propósito (sin router): descarta el estado de cliente de una sesión muerta.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  location.assign(`/login?next=${next}`);
}

/**
 * Constant: LEAD_SECONDS
 *
 * Margen antes de `exp` con el que se programa el refresco proactivo.
 */
const LEAD_SECONDS = 60;
/** Suelo del temporizador: evita un bucle de refrescos si el access dura menos que el margen. */
const MIN_DELAY_MS = 1_000;
/** ±5 s aleatorios: las pestañas abiertas a la vez no disparan el refresh en el mismo instante. */
const JITTER_MS = 5_000;

/**
 * Function: scheduleProactiveRefresh
 *
 * Refresco proactivo: cuando quedan < 60 s de access, refresca una vez. `onDone` solo se llama si el refresco tuvo éxito. Devuelve el cancelador.
 * El temporizador lleva un jitter de ±5 s y un suelo de 1 s.
 *
 * Parameters:
 *
 *    exp    - `exp` del access en segundos Unix; `null` no programa nada.
 *    onDone - Se llama tras un refresco exitoso.
 *
 * Returns:
 *
 *    Función que cancela el temporizador.
 */
export function scheduleProactiveRefresh(exp: number | null, onDone?: () => void): () => void {
  if (!exp) return () => undefined;
  const jitter = (Math.random() * 2 - 1) * JITTER_MS;
  const ms = Math.max(MIN_DELAY_MS, (exp - LEAD_SECONDS) * 1000 - Date.now() + jitter);
  const id = setTimeout(() => { void refreshOnce().then((ok) => { if (ok) onDone?.(); }); }, ms);
  return () => clearTimeout(id);
}

/**
 * Function: useSessionKeepAlive
 *
 * Mantiene viva la sesión de una pestaña abierta: lee `exp` del BFF, refresca antes de caducar y se reprograma.
 * Sin red o sin sesión no hace nada: <apiFetch> se encarga del refresh reactivo tras un 401. Lo usan los shells de tenant y plataforma.
 */
export function useSessionKeepAlive(): void {
  useEffect(() => {
    let cancelled = false;
    let cancel: () => void = () => undefined;
    const arm = async (): Promise<void> => {
      try {
        const res = await fetch('/bff/auth/session', { credentials: 'same-origin', cache: 'no-store' });
        if (!res.ok || cancelled) return;
        const s = (await res.json()) as { authenticated?: boolean; exp?: number | null };
        if (cancelled || !s.authenticated) return;
        cancel = scheduleProactiveRefresh(s.exp ?? null, () => { if (!cancelled) void arm(); });
      } catch { /* sin red: apiFetch se encarga del refresh reactivo */ }
    };
    void arm();
    return () => { cancelled = true; cancel(); };
  }, []);
}
