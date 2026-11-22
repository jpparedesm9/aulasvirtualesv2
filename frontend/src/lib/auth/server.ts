import 'server-only';
import { cache } from 'react';
import { cookies, headers } from 'next/headers';
import { notFound, redirect } from 'next/navigation';
import { COOKIE } from './cookies';
import { isExpired } from './jwt';
import { hasRetryMark, markRetry, stripRetryMark } from './retry-mark';
import { getMaintenance } from '@/lib/site/maintenance';
import { fetchBackend } from '@/lib/tenant/server';
import { tenantRequest } from '@/lib/tenant/request';
import type { MeResponse } from '@/lib/tenant/types';

/**
 * File: server.ts
 *
 * Session guards for Server Components and pages: reading the cookie, `/me` per request, `requireSession` and
 * `requireCapability`, and authenticated calls to the backend (`serverApi`). Server only. The authority over the token is the backend:
 * here only `exp` is read (<decodeJwtExp>) to decide redirects.
 *
 * See Also:
 *
 *    <proxy>, <tenantRequest>, <fetchBackend>
 */

/**
 * Function: getSession
 *
 * Session from the cookie, without calling the backend.
 *
 * Returns:
 *
 *    `{ access, kind }`, or `null` if `av_at` is missing, expired, or `av_kind` is neither `USER` nor `PLATFORM`.
 */
export async function getSession(): Promise<{ access: string; kind: 'USER' | 'PLATFORM' } | null> {
  const c = await cookies();
  const access = c.get(COOKIE.access)?.value;
  const kind = c.get(COOKIE.kind)?.value;
  if (!access || isExpired(access) || (kind !== 'USER' && kind !== 'PLATFORM')) return null;
  return { access, kind };
}

/**
 * Function: getMe
 *
 * /me of the current user, once per request (memoized with React's `cache`).
 *
 * Returns:
 *
 *    <MeResponse>, or `null` if there is no session or the backend answers 401. Throws on any other error.
 */
export const getMe = cache(async (): Promise<MeResponse | null> => {
  const session = await getSession();
  if (!session) return null;
  const { host } = await tenantRequest();
  const res = await fetchBackend('/api/auth/me', { host, accessToken: session.access, cache: 'no-store' });
  if (res.status === 401) return null;
  if (!res.ok) throw new Error(`me failed: ${res.status}`);
  return (await res.json()) as MeResponse;
});

/**
 * Function: requireSession
 *
 * Without a valid session (or /me rejected) → /bff/auth/refresh?next=<next with r=1>: rotates the refresh token and returns to `next` (the BFF
 * keeps `r=1`), or falls to /login. If on return /me still gives 401 (suspended/deleted user, misaligned key),
 * refreshing again would be a loop and the session is closed through /bff/auth/logout?next=.
 * Redirects to `/maintenance` if the institution is under maintenance, except for platform users or those with the
 * `tenant:maintenance:bypass` capability.
 *
 * Parameters:
 *
 *    nextPath - Path to return to after the refresh.
 *    load     - Optional; see the second overload.
 *
 * Returns:
 *
 *    `{ me, access }` (plus `data` with `load`). It does not return if it redirects.
 */
export async function requireSession(nextPath: string): Promise<{ me: MeResponse; access: string }>;
/**
 * Function: requireSession (with load)
 *
 * With `load`, the page data is requested with the cookie token AT THE SAME TIME as /me (instead of waiting for /me and requesting it afterwards:
 * one fewer round trip per navigation). Permission is still checked with /me; if there is no session or it fails, `load` is not awaited.
 */
export async function requireSession<T>(nextPath: string, load: (access: string) => Promise<T>): Promise<{ me: MeResponse; access: string; data: T }>;
export async function requireSession<T>(nextPath: string, load?: (access: string) => Promise<T>): Promise<{ me: MeResponse; access: string; data?: T }> {
  const early = load ? await startLoad(load) : null;
  const auth = await authenticate(nextPath);
  return load ? { ...auth, data: await (early?.data ?? load(auth.access)) } : auth;
}

/**
 * Function: startLoad
 *
 * Starts `load` right away (only if there is a valid cookie) and avoids the unhandled rejection if /me later sends to another page. Returns the promise
 * inside an object: an `async` function that returned the bare promise would flatten it and `await` would wait for the data before /me.
 */
async function startLoad<T>(load: (access: string) => Promise<T>): Promise<{ data: Promise<T> } | null> {
  const session = await getSession();
  if (!session) return null;
  const data = load(session.access);
  data.catch(() => undefined);
  return { data };
}

/**
 * Function: authenticate
 *
 * Core of <requireSession>: `/me` and the maintenance status in parallel, and refresh/logout/maintenance redirects.
 * The maintenance status is only queried in an institution with a `USER` session.
 */
async function authenticate(nextPath: string): Promise<{ me: MeResponse; access: string }> {
  const session = await getSession();
  const { host, kind } = await tenantRequest();
  // The maintenance status is requested AT THE SAME TIME as /me (and the page load). Only in a tenant and with a user session:
  // the platform console and platform sessions are never blocked.
  const [me, maintenance] = session
    ? await Promise.all([getMe(), kind === 'tenant' && session.kind === 'USER' ? getMaintenance(host) : null])
    : [null, null];
  if (!session || !me) {
    const requested = (await headers()).get('x-pathname') ?? nextPath;
    if (session && hasRetryMark(requested)) redirect(`/bff/auth/logout?next=${encodeURIComponent(stripRetryMark(nextPath))}`);
    // `r=1` already in the outgoing `next`: if the refresh succeeds and /me gives 401 again, the second pass falls into the logout branch.
    redirect(`/bff/auth/refresh?next=${encodeURIComponent(markRetry(stripRetryMark(nextPath)))}`);
  }
  // Never to /login (a student with an expired access already refreshed above): the screen lives at /maintenance.
  if (maintenance?.active && me.kind !== 'PLATFORM' && !hasCapability(me, 'tenant:maintenance:bypass')) redirect('/maintenance');
  return { me, access: session.access };
}

/**
 * Function: hasCapability
 *
 * Does the user have the capability? `platform:*` grants all of them.
 *
 * Parameters:
 *
 *    me         - Current user.
 *    capability - Capability code (e.g. `tenant:maintenance:bypass`).
 */
export function hasCapability(me: MeResponse, capability: string): boolean {
  return me.capabilities.includes(capability) || me.capabilities.includes('platform:*');
}

/**
 * Function: requireCapability
 *
 * Like <requireSession>, and additionally redirects to `/forbidden` if the user lacks the capability (<hasCapability>). With `load` it loads
 * the page data in parallel with `/me`.
 *
 * Parameters:
 *
 *    nextPath   - Path to return to after the refresh.
 *    capability - Required capability.
 *    load       - Optional; receives the access token.
 *
 * Returns:
 *
 *    `{ me, access }` (plus `data` with `load`).
 */
export async function requireCapability(nextPath: string, capability: string): Promise<{ me: MeResponse; access: string }>;
export async function requireCapability<T>(nextPath: string, capability: string, load: (access: string) => Promise<T>): Promise<{ me: MeResponse; access: string; data: T }>;
export async function requireCapability<T>(nextPath: string, capability: string, load?: (access: string) => Promise<T>): Promise<{ me: MeResponse; access: string; data?: T }> {
  const early = load ? await startLoad(load) : null;
  const auth = await authenticate(nextPath);
  if (!hasCapability(auth.me, capability)) redirect('/forbidden');
  return load ? { ...auth, data: await (early?.data ?? load(auth.access)) } : auth;
}

/**
 * Function: redirectOnMaintenance
 *
 * A 503 `MAINTENANCE` from the backend (the institution entered maintenance between the guard and the data load) leads to the maintenance
 * screen, as `apiFetch` does on the client, instead of falling into error.tsx.
 */
async function redirectOnMaintenance(res: Response): Promise<void> {
  if (res.status !== 503) return;
  const code = await res.clone().json().then((p: unknown) => (p && typeof p === 'object' ? (p as { code?: unknown }).code : null), () => null);
  if (code === 'MAINTENANCE') redirect('/maintenance');
}

/**
 * Function: serverApi
 *
 * Authenticated call to the backend from Server Components. Throws on !ok (pages show error.tsx); maintenance 503 → `/maintenance`.
 * It does not use the cache (`no-store`).
 *
 * Parameters:
 *
 *    path   - Backend path with a leading slash.
 *    access - Access token.
 *    init   - Extra `fetch` options.
 *
 * Returns:
 *
 *    The JSON body.
 */
export async function serverApi<T>(path: string, access: string, init: RequestInit = {}): Promise<T> {
  const { host } = await tenantRequest();
  const res = await fetchBackend(path, { host, accessToken: access, cache: 'no-store', ...init });
  await redirectOnMaintenance(res);
  if (!res.ok) throw new Error(`${path} → ${res.status}`);
  return (await res.json()) as T;
}

/**
 * Function: serverApiOrNull
 *
 * Like <serverApi>, but 403/404 return `null` (the resource exists but the user lacks permission, or it does not exist).
 */
export async function serverApiOrNull<T>(path: string, access: string): Promise<T | null> {
  const { host } = await tenantRequest();
  const res = await fetchBackend(path, { host, accessToken: access, cache: 'no-store' });
  if (res.status === 403 || res.status === 404) return null;
  await redirectOnMaintenance(res);
  if (!res.ok) throw new Error(`${path} → ${res.status}`);
  return (await res.json()) as T;
}

/**
 * Function: loadWithPrimary
 *
 * Loads in parallel a primary resource (`null` = does not exist or no permission → `notFound()`) and those that depend on it, instead of waiting for the
 * primary and requesting the others afterwards (one fewer trip to the backend per navigation). If the primary exists, a failure of the others is rethrown
 * as is (the page falls into error.tsx, as before); if it does not exist, the failures of the others (cascading 404/403) are ignored.
 * Meant for `requireSession(path, (access) => loadWithPrimary(...))`.
 *
 * Parameters:
 *
 *    primary - Primary resource; `null` or `undefined` → `notFound()`.
 *    rest    - Remaining promises.
 *
 * Returns:
 *
 *    `[primary, ...rest]`.
 */
export async function loadWithPrimary<P, R extends unknown[]>(primary: Promise<P | null>, rest: [...{ [K in keyof R]: Promise<R[K]> }]): Promise<[P, ...R]> {
  const [first, ...others] = await Promise.allSettled([primary, ...rest]);
  if (first.status === 'rejected') throw first.reason;
  if (first.value == null) notFound();
  const values = others.map((r) => { if (r.status === 'rejected') throw r.reason; return r.value; }) as unknown as R;
  return [first.value, ...values];
}
