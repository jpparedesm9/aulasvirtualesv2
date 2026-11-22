'use client';
import { useEffect, useState, useSyncExternalStore } from 'react';

/**
 * File: pending.ts
 *
 * Global "pending navigation" signals that feed the top bar and the skeleton (NavigationFeedback, ADR-0029).
 */

/**
 * Constant: NAV_DELAYS
 *
 * Navigation feedback thresholds (ms). Below ~0.1 s it feels instantaneous and up to ~1 s no notice is needed (Nielsen):
 * the new page is rendered directly. The menu item reacts at 150 ms (CSS), the top bar at 400 ms (like Turbo's,
 * 500 ms) and the skeleton over the previous page only if 1 s passes.
 */
export const NAV_DELAYS = { item: 150, bar: 400, skeleton: 1000 } as const;

let inFlight = 0;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());

/**
 * Function: beginNavigation
 *
 * Registers a navigation in progress; returns the function that releases it (idempotent).
 *
 * Returns:
 *
 *    Function that releases the navigation (calling it twice does not decrement twice).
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
 * Cap of a pending full navigation: after this time it is considered cancelled (Esc, download, destination that does not load).
 */
const LEAVE_TIMEOUT_MS = 10_000;

/**
 * Function: leavePage
 *
 * Full navigation in progress (another host, form, sign-in provider): counts as pending until the page unloads.
 * It releases itself if the browser returns this same page from its back/forward cache (`pageshow` with `persisted`), so that it
 * does not come back covered, and after 10 s in case the person cancelled the navigation.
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
 * Is any navigation between links in progress? (Next only exposes the state per link: `useLinkStatus`.)
 */
export function usePendingNavigation(): boolean {
  return useSyncExternalStore(subscribe, () => inFlight > 0, () => false);
}

/**
 * Function: useDelayedFlag
 *
 * True only when `active` has been true for `delayMs` in a row; goes back to false as soon as it stops being so.
 *
 * Parameters:
 *
 *    active  - Condition to delay.
 *    delayMs - Wait in milliseconds (typically a value of <NAV_DELAYS>).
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
