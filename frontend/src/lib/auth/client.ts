'use client';
import { useEffect } from 'react';

// Módulo client-safe: no importar `server-only` ni nada que lea secretos.

let inflight: Promise<boolean> | null = null;

/** Un único refresh en vuelo por pestaña: el backend revoca la familia ante reutilización. */
export function refreshOnce(): Promise<boolean> {
  if (!inflight) {
    inflight = fetch('/bff/auth/refresh', { method: 'POST', headers: { 'content-type': 'application/json' }, credentials: 'same-origin' })
      .then((r) => r.ok)
      .catch(() => false)
      .finally(() => { inflight = null; });
  }
  return inflight;
}

export function __resetRefreshForTests(): void { inflight = null; }

export function redirectToLogin(): void {
  const next = encodeURIComponent(location.pathname + location.search);
  // Navegación completa a propósito (sin router): descarta el estado de cliente de una sesión muerta.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  location.assign(`/login?next=${next}`);
}

const LEAD_SECONDS = 60;
/** Suelo del temporizador: evita un bucle de refrescos si el access dura menos que el margen. */
const MIN_DELAY_MS = 1_000;

/** Refresco proactivo: cuando quedan < 60 s de access, refresca una vez. `onDone` solo se llama si el refresco tuvo éxito. Devuelve el cancelador. */
export function scheduleProactiveRefresh(exp: number | null, onDone?: () => void): () => void {
  if (!exp) return () => undefined;
  const ms = Math.max(MIN_DELAY_MS, (exp - LEAD_SECONDS) * 1000 - Date.now());
  const id = setTimeout(() => { void refreshOnce().then((ok) => { if (ok) onDone?.(); }); }, ms);
  return () => clearTimeout(id);
}

/** Mantiene viva la sesión de una pestaña abierta: lee `exp` del BFF, refresca antes de caducar y se reprograma. */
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
