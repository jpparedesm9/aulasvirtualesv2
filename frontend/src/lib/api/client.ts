import { ApiError, parseProblem } from './problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';

/**
 * File: client.ts
 *
 * Browser HTTP client towards the BFF (`/bff/...`): JSON by default, problem+json errors as <ApiError>, retry after a 401
 * with a single-flight refresh (<refreshOnce>) and a jump to /maintenance on a 503 `MAINTENANCE`.
 */

/**
 * Variable: maintenanceRedirected
 *
 * A single navigation to /maintenance per page load: several in-flight requests fail at once with the same 503.
 */
let maintenanceRedirected = false;
/**
 * Constant: REARM_MS
 *
 * If the navigation is cancelled (beforeunload, network), the flag is re-armed after a few seconds so later redirects are not disabled.
 */
const REARM_MS = 5_000;
/**
 * Function: __resetMaintenanceRedirectForTests
 *
 * For tests only.
 */
export function __resetMaintenanceRedirectForTests(): void { maintenanceRedirected = false; }

function redirectToMaintenance(): void {
  if (maintenanceRedirected || location.pathname === '/maintenance') return;
  maintenanceRedirected = true;
  setTimeout(() => { maintenanceRedirected = false; }, REARM_MS);
  // Full navigation on purpose: the screen is a server route and discards client state.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  location.assign('/maintenance');
}

/**
 * Interface: ApiInit
 *
 * Options of <apiFetch>: those of `RequestInit` with a free-form `body` (object → JSON; `FormData` is sent as is).
 *
 * Properties:
 *
 *    retry         - With `false` it does not retry after a 401 (the internal retry already disables it).
 *    redirectOn401 - With `false`, a 401 without a recoverable session throws the error without going to /login (background requests that must not interrupt what the user is doing). Defaults to `true`.
 */
export interface ApiInit extends Omit<RequestInit, 'body'> {
  body?: unknown;
  retry?: boolean;
  /** With `false`, a 401 without a recoverable session throws the error without going to /login (background requests that must not interrupt what the user is doing). Defaults to `true`. */
  redirectOn401?: boolean;
}

/**
 * Function: apiFetch
 *
 * fetch to the BFF: JSON by default, problem+json → ApiError, a single retry after a 401 with a single-flight refresh.
 *
 * Only a 401 with code `TOKEN_INVALID` or `UNAUTHORIZED` triggers the refresh; if it fails, it redirects to /login (unless `redirectOn401: false`)
 * and rethrows the error. A 503 `MAINTENANCE` leads to /maintenance. 202/204 responses without a body return `undefined`.
 *
 * Parameters:
 *
 *    path - Path under `/bff/` (the leading slash is optional).
 *    init - See <ApiInit>.
 *
 * Returns:
 *
 *    The response JSON; throws <ApiError> if it is not ok.
 */
export async function apiFetch<T = unknown>(path: string, init: ApiInit = {}): Promise<T> {
  const { body, retry = true, redirectOn401 = true, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('accept', 'application/json, application/problem+json');
  const isForm = typeof FormData !== 'undefined' && body instanceof FormData;
  if (body !== undefined && !isForm) h.set('content-type', 'application/json');
  const res = await fetch(`/bff/${path.replace(/^\/+/, '')}`, { ...rest, headers: h, body: body === undefined ? undefined : isForm ? (body as FormData) : JSON.stringify(body), credentials: 'same-origin' });
  if (res.ok) {
    // 202/204 arrive without a body (e.g. password-reset/request): empty → undefined.
    const text = await res.text();
    return (text ? JSON.parse(text) : undefined) as T;
  }
  const err = await parseProblem(res);
  if (res.status === 401 && retry && (err.code === 'TOKEN_INVALID' || err.code === 'UNAUTHORIZED')) {
    const ok = await refreshOnce();
    if (ok) return apiFetch<T>(path, { ...init, retry: false });
    if (redirectOn401) redirectToLogin();
  }
  if (res.status === 503 && err.code === 'MAINTENANCE') redirectToMaintenance();
  throw err;
}

/**
 * Constant: api
 *
 * Shortcuts of <apiFetch> per method (`get`, `post`, `put`, `patch`, `delete`).
 */
export const api = {
  get: <T>(path: string) => apiFetch<T>(path),
  post: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'POST', body }),
  put: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PUT', body }),
  patch: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PATCH', body }),
  delete: <T>(path: string) => apiFetch<T>(path, { method: 'DELETE' }),
};
export { ApiError };
