'use client';
import { useEffect } from 'react';

/**
 * File: client.ts
 *
 * Session renewal in the browser: a single refresh per tab and across tabs, proactive refresh before the access token
 * expires, and redirect to /login. Client-safe module: do not import `server-only` or anything that reads secrets.
 *
 * See Also:
 *
 *    <apiFetch>, <proxy>
 */

/**
 * Variable: inflight
 *
 * In-flight refresh of this tab (single-flight); cleared when it finishes.
 */
let inflight: Promise<boolean> | null = null;

/**
 * Constant: LOCK_NAME
 *
 * Name of the Web Lock shared across tabs of the same origin.
 */
const LOCK_NAME = 'av-refresh';
/** If, on entering the lock, the access still lasts longer than this, another tab has just refreshed: do not rotate again. */
const FRESH_SECONDS = 120;
/** A hung fetch inside the lock would hold it for all tabs: it is aborted after 10 s. */
const LOCK_FETCH_TIMEOUT_MS = 10_000;

/**
 * Function: postRefresh
 *
 * `POST /bff/auth/refresh` (the BFF rotates the refresh token and rewrites the cookies).
 *
 * Returns:
 *
 *    `true` if the BFF answered ok; `false` on any failure (including the 10 s timeout).
 */
async function postRefresh(): Promise<boolean> {
  return fetch('/bff/auth/refresh', { method: 'POST', headers: { 'content-type': 'application/json' }, credentials: 'same-origin', signal: AbortSignal.timeout(LOCK_FETCH_TIMEOUT_MS) })
    .then((r) => r.ok)
    .catch(() => false);
}

/**
 * Function: alreadyFresh
 *
 * Did another tab already renew the access? (shared cookie: /bff/auth/session reflects the latest refresh).
 *
 * Returns:
 *
 *    `true` if there is a session and `exp` exceeds now + `FRESH_SECONDS`; `false` in any other case or on error.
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
 * A single in-flight refresh per tab (shared promise) and, across tabs, serialized with Web Locks: the backend revokes
 * the family of refresh tokens on reuse (outside the backend's grace window), so two tabs with the same
 * cookie must not rotate at the same time. Inside the lock, if another tab already renewed (exp > now + 120 s) the POST is skipped. Without `navigator.locks`
 * (old browsers, jsdom) only the tab's single-flight applies.
 *
 * Returns:
 *
 *    Promise that resolves `true` if the session was renewed and `false` if not (never rejects).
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
 * For tests only: discards the in-flight refresh.
 */
export function __resetRefreshForTests(): void { inflight = null; }

/**
 * Function: redirectToLogin
 *
 * Goes to `/login?next=<current path>` with a full navigation.
 */
export function redirectToLogin(): void {
  const next = encodeURIComponent(location.pathname + location.search);
  // Full navigation on purpose (no router): discards the client state of a dead session.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  location.assign(`/login?next=${next}`);
}

/**
 * Constant: LEAD_SECONDS
 *
 * Margin before `exp` with which the proactive refresh is scheduled.
 */
const LEAD_SECONDS = 60;
/** Timer floor: avoids a refresh loop if the access lasts less than the margin. */
const MIN_DELAY_MS = 1_000;
/** ±5 s random: tabs opened at the same time do not fire the refresh at the same instant. */
const JITTER_MS = 5_000;

/**
 * Function: scheduleProactiveRefresh
 *
 * Proactive refresh: when < 60 s of access remain, it refreshes once. `onDone` is only called if the refresh succeeded. Returns the canceller.
 * The timer carries a ±5 s jitter and a 1 s floor.
 *
 * Parameters:
 *
 *    exp    - `exp` of the access in Unix seconds; `null` schedules nothing.
 *    onDone - Called after a successful refresh.
 *
 * Returns:
 *
 *    Function that cancels the timer.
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
 * Keeps the session of an open tab alive: reads `exp` from the BFF, refreshes before it expires and reschedules itself.
 * Without network or without a session it does nothing: <apiFetch> takes care of the reactive refresh after a 401. Used by the tenant and platform shells.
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
      } catch { /* no network: apiFetch takes care of the reactive refresh */ }
    };
    void arm();
    return () => { cancelled = true; cancel(); };
  }, []);
}
