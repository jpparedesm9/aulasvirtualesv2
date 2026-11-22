'use client';
import { useEffect, useState, useSyncExternalStore } from 'react';

/**
 * File: pending.ts
 *
 * Señales globales de «navegación pendiente» que alimentan la barra superior y el esqueleto (NavigationFeedback, ADR-0029).
 */

/**
 * Constant: NAV_DELAYS
 *
 * Umbrales de feedback de navegación (ms). Por debajo de ~0,1 s se siente instantáneo y hasta ~1 s no hace falta aviso (Nielsen):
 * la página nueva se renderiza directa. El ítem del menú reacciona a los 150 ms (CSS), la barra superior a los 400 ms (como la de
 * Turbo, 500 ms) y el esqueleto sobre la página anterior solo si pasa 1 s.
 */
export const NAV_DELAYS = { item: 150, bar: 400, skeleton: 1000 } as const;

let inFlight = 0;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());

/**
 * Function: beginNavigation
 *
 * Registra una navegación en curso; devuelve la función que la libera (idempotente).
 *
 * Returns:
 *
 *    Función que libera la navegación (llamarla dos veces no descuenta dos veces).
 */
export function beginNavigation(): () => void {
  inFlight++;
  emit();
  let released = false;
  return () => {
    if (released) return;
    released = true;
    inFlight--;
    emit();
  };
}

/**
 * Constant: LEAVE_TIMEOUT_MS
 *
 * Tope de una navegación completa pendiente: pasado este tiempo se da por cancelada (Esc, descarga, destino que no carga).
 */
const LEAVE_TIMEOUT_MS = 10_000;

/**
 * Function: leavePage
 *
 * Navegación completa en curso (otro host, formulario, proveedor de acceso): cuenta como pendiente hasta que la página se descarga.
 * Se suelta sola si el navegador devuelve esta misma página desde su caché de atrás/adelante (`pageshow` con `persisted`), para que
 * no vuelva tapada, y a los 10 s por si la persona canceló la navegación.
 */
export function leavePage(): void {
  const release = beginNavigation();
  const done = () => { clearTimeout(timer); window.removeEventListener('pageshow', onShow); release(); };
  const onShow = (e: PageTransitionEvent) => { if (e.persisted) done(); };
  const timer = setTimeout(done, LEAVE_TIMEOUT_MS);
  window.addEventListener('pageshow', onShow);
}

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/**
 * Function: usePendingNavigation
 *
 * ¿Hay alguna navegación entre enlaces en curso? (Next solo expone el estado por enlace: `useLinkStatus`.)
 */
export function usePendingNavigation(): boolean {
  return useSyncExternalStore(subscribe, () => inFlight > 0, () => false);
}

/**
 * Function: useDelayedFlag
 *
 * Verdadero solo cuando `active` lleva `delayMs` seguido en verdadero; vuelve a falso en cuanto deja de estarlo.
 *
 * Parameters:
 *
 *    active  - Condición a retrasar.
 *    delayMs - Espera en milisegundos (típicamente un valor de <NAV_DELAYS>).
 */
export function useDelayedFlag(active: boolean, delayMs: number): boolean {
  const [elapsed, setElapsed] = useState(false);
  useEffect(() => {
    if (!active) return;
    const id = setTimeout(() => setElapsed(true), delayMs);
    return () => { clearTimeout(id); setElapsed(false); };
  }, [active, delayMs]);
  return active && elapsed;
}
