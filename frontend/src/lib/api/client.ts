import { ApiError, parseProblem } from './problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';

export interface ApiInit extends Omit<RequestInit, 'body'> { body?: unknown; retry?: boolean }

/** fetch al BFF: JSON por defecto, problem+json → ApiError, reintento único tras 401 con refresh single-flight. */
export async function apiFetch<T = unknown>(path: string, init: ApiInit = {}): Promise<T> {
  const { body, retry = true, headers, ...rest } = init;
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
    redirectToLogin();
  }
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
