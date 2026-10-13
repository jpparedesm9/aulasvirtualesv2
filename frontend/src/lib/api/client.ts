import { ApiError, parseProblem } from './problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';

/** Una sola navegación a /maintenance por carga de página: varias peticiones en vuelo fallan a la vez con el mismo 503. */
let maintenanceRedirected = false;
/** Si la navegación se cancela (beforeunload, red), el indicador se rearma pasados unos segundos para no desactivar redirecciones posteriores. */
const REARM_MS = 5_000;
export function __resetMaintenanceRedirectForTests(): void { maintenanceRedirected = false; }

function redirectToMaintenance(): void {
  if (maintenanceRedirected || location.pathname === '/maintenance') return;
  maintenanceRedirected = true;
  setTimeout(() => { maintenanceRedirected = false; }, REARM_MS);
  // Navegación completa a propósito: la pantalla es una ruta del servidor y descarta el estado de cliente.
  // eslint-disable-next-line @next/next/no-location-assign-relative-destination
  location.assign('/maintenance');
}

export interface ApiInit extends Omit<RequestInit, 'body'> {
  body?: unknown;
  retry?: boolean;
  /** Con `false`, un 401 sin sesión recuperable lanza el error sin llevar a /login (peticiones de segundo plano que no deben interrumpir lo que el usuario hace). Por defecto `true`. */
  redirectOn401?: boolean;
}

/** fetch al BFF: JSON por defecto, problem+json → ApiError, reintento único tras 401 con refresh single-flight. */
export async function apiFetch<T = unknown>(path: string, init: ApiInit = {}): Promise<T> {
  const { body, retry = true, redirectOn401 = true, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('accept', 'application/json, application/problem+json');
  const isForm = typeof FormData !== 'undefined' && body instanceof FormData;
  if (body !== undefined && !isForm) h.set('content-type', 'application/json');
  const res = await fetch(`/bff/${path.replace(/^\/+/, '')}`, { ...rest, headers: h, body: body === undefined ? undefined : isForm ? (body as FormData) : JSON.stringify(body), credentials: 'same-origin' });
  if (res.ok) {
    // 202/204 llegan sin cuerpo (p. ej. password-reset/request): vacío → undefined.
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

export const api = {
  get: <T>(path: string) => apiFetch<T>(path),
  post: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'POST', body }),
  put: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PUT', body }),
  patch: <T>(path: string, body?: unknown) => apiFetch<T>(path, { method: 'PATCH', body }),
  delete: <T>(path: string) => apiFetch<T>(path, { method: 'DELETE' }),
};
export { ApiError };
