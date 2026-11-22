'use client';
import { useSyncExternalStore } from 'react';

/**
 * File: nav-open.ts
 *
 * Lo que el usuario plegó o desplegó en el menú lateral (`id → abierto`), recordado por navegador. Un único almacén para el menú de
 * escritorio y el de móvil (son dos `Sidebar`). En el servidor y en la hidratación no hay preferencias: se pinta lo predeterminado y
 * `useSyncExternalStore` vuelve a pintar con lo guardado justo después.
 *
 * Se guarda en `localStorage` bajo la clave `aulas:nav:open`; sin almacenamiento la preferencia vive solo en memoria, y un
 * contenido inválido se ignora (solo se aceptan valores booleanos).
 */
const KEY = 'aulas:nav:open';
type Prefs = Readonly<Record<string, boolean>>;
const EMPTY: Prefs = {};

let cache: Prefs | null = null;
const listeners = new Set<() => void>();

function read(): Prefs {
  if (cache) return cache;
  try {
    const parsed: unknown = JSON.parse(window.localStorage.getItem(KEY) ?? '{}');
    cache = parsed && typeof parsed === 'object' && !Array.isArray(parsed)
      ? Object.fromEntries(Object.entries(parsed).filter(([, v]) => typeof v === 'boolean')) as Prefs
      : EMPTY;
  } catch {
    cache = EMPTY;
  }
  return cache;
}

function write(next: Prefs) {
  cache = next;
  try {
    if (Object.keys(next).length === 0) window.localStorage.removeItem(KEY);
    else window.localStorage.setItem(KEY, JSON.stringify(next));
  } catch {
    /* sin almacenamiento: la preferencia vive solo en memoria */
  }
  listeners.forEach((l) => l());
}

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/**
 * Function: useNavOpenPrefs
 *
 * Preferencias actuales (`id → abierto`); en servidor e hidratación devuelve un objeto vacío.
 */
export function useNavOpenPrefs(): Prefs {
  return useSyncExternalStore(subscribe, read, () => EMPTY);
}

/**
 * Function: setNavOpen
 *
 * Fija (`true`/`false`) u olvida (`undefined`, vuelve a lo predeterminado) la preferencia de un agrupador.
 *
 * Parameters:
 *
 *    id   - Identificador del agrupador del menú.
 *    open - Estado deseado, o `undefined` para olvidarlo.
 */
export function setNavOpen(id: string, open: boolean | undefined) {
  const current = read();
  if (current[id] === open) return;
  const next = { ...current };
  if (open === undefined) delete next[id]; else next[id] = open;
  write(next);
}

/**
 * Function: __resetNavOpenForTests
 *
 * Solo para tests: descarta la caché en memoria.
 */
export function __resetNavOpenForTests() { cache = null; }
