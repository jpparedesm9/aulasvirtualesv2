'use client';
import { useSyncExternalStore } from 'react';

/**
 * File: nav-open.ts
 *
 * What the user collapsed or expanded in the side menu (`id → open`), remembered per browser. A single store for the desktop
 * and the mobile menu (they are two `Sidebar`s). On the server and during hydration there are no preferences: the default is painted and
 * `useSyncExternalStore` repaints with the stored value right afterwards.
 *
 * It is saved in `localStorage` under the key `aulas:nav:open`; without storage the preference lives only in memory, and
 * invalid content is ignored (only boolean values are accepted).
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
    /* no storage: the preference lives only in memory */
  }
  listeners.forEach((l) => l());
}

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/**
 * Function: useNavOpenPrefs
 *
 * Current preferences (`id → open`); on the server and during hydration it returns an empty object.
 */
export function useNavOpenPrefs(): Prefs {
  return useSyncExternalStore(subscribe, read, () => EMPTY);
}

/**
 * Function: setNavOpen
 *
 * Sets (`true`/`false`) or forgets (`undefined`, goes back to the default) the preference of a group.
 *
 * Parameters:
 *
 *    id   - Identifier of the menu group.
 *    open - Desired state, or `undefined` to forget it.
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
 * For tests only: discards the in-memory cache.
 */
export function __resetNavOpenForTests() { cache = null; }
