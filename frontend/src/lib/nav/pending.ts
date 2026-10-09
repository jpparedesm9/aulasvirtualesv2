'use client';
import { useEffect, useState, useSyncExternalStore } from 'react';

/**
 * Umbrales de feedback de navegación (ms). Por debajo de ~0,1 s se siente instantáneo y hasta ~1 s no hace falta aviso (Nielsen):
 * la página nueva se renderiza directa. El ítem del menú reacciona a los 150 ms (CSS), la barra superior a los 400 ms (como la de
 * Turbo, 500 ms) y el esqueleto sobre la página anterior solo si pasa 1 s.
 */
export const NAV_DELAYS = { item: 150, bar: 400, skeleton: 1000 } as const;

let inFlight = 0;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());

/** Registra una navegación en curso; devuelve la función que la libera (idempotente). */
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

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/** ¿Hay alguna navegación entre enlaces en curso? (Next solo expone el estado por enlace: `useLinkStatus`.) */
export function usePendingNavigation(): boolean {
  return useSyncExternalStore(subscribe, () => inFlight > 0, () => false);
}

/** Verdadero solo cuando `active` lleva `delayMs` seguido en verdadero; vuelve a falso en cuanto deja de estarlo. */
export function useDelayedFlag(active: boolean, delayMs: number): boolean {
  const [elapsed, setElapsed] = useState(false);
  useEffect(() => {
    if (!active) return;
    const id = setTimeout(() => setElapsed(true), delayMs);
    return () => { clearTimeout(id); setElapsed(false); };
  }, [active, delayMs]);
  return active && elapsed;
}
