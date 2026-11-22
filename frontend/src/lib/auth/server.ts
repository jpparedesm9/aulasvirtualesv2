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
 * Guardias de sesión para Server Components y páginas: lectura de la cookie, `/me` por petición, `requireSession` y
 * `requireCapability`, y llamadas autenticadas al backend (`serverApi`). Solo servidor. La autoridad sobre el token es el backend:
 * aquí solo se lee `exp` (<decodeJwtExp>) para decidir redirecciones.
 *
 * See Also:
 *
 *    <proxy>, <tenantRequest>, <fetchBackend>
 */

/**
 * Function: getSession
 *
 * Sesión de la cookie, sin llamar al backend.
 *
 * Returns:
 *
 *    `{ access, kind }`, o `null` si falta `av_at`, está caducado o `av_kind` no es `USER` ni `PLATFORM`.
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
 * /me del usuario actual, una vez por petición (memoizado con `cache` de React).
 *
 * Returns:
 *
 *    <MeResponse>, o `null` si no hay sesión o el backend responde 401. Lanza ante otro error.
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
 * Sin sesión válida (o /me rechazado) → /bff/auth/refresh?next=<next con r=1>: rota el refresh token y vuelve a `next` (el BFF
 * conserva `r=1`), o cae en /login. Si al volver /me sigue dando 401 (usuario suspendido/borrado, clave desalineada),
 * refrescar de nuevo sería un bucle y se cierra la sesión por /bff/auth/logout?next=.
 * Redirige a `/maintenance` si la institución está en mantenimiento, salvo usuarios de plataforma o con la capacidad
 * `tenant:maintenance:bypass`.
 *
 * Parameters:
 *
 *    nextPath - Ruta a la que volver tras el refresh.
 *    load     - Opcional; ver la segunda sobrecarga.
 *
 * Returns:
 *
 *    `{ me, access }` (más `data` con `load`). No devuelve si redirige.
 */
export async function requireSession(nextPath: string): Promise<{ me: MeResponse; access: string }>;
/**
 * Function: requireSession (con load)
 *
 * Con `load`, los datos de la página se piden con el token de la cookie A LA VEZ que /me (en vez de esperar a /me y pedirlos después:
 * una ida y vuelta menos por navegación). El permiso se sigue comprobando con /me; si no hay sesión o falla, `load` no se espera.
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
 * Lanza `load` ya (solo si hay cookie válida) y evita el rechazo sin manejar si luego /me manda a otra página. Devuelve la promesa
 * dentro de un objeto: una función `async` que devolviera la promesa a pelo la aplanaría y `await` esperaría los datos antes de /me.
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
 * Núcleo de <requireSession>: `/me` y el estado de mantenimiento en paralelo, y redirecciones de refresh/logout/mantenimiento.
 * El estado de mantenimiento solo se consulta en una institución con sesión `USER`.
 */
async function authenticate(nextPath: string): Promise<{ me: MeResponse; access: string }> {
  const session = await getSession();
  const { host, kind } = await tenantRequest();
  // El estado de mantenimiento se pide A LA VEZ que /me (y que la carga de la página). Solo en un tenant y con sesión de usuario:
  // la consola de plataforma y las sesiones de plataforma nunca se bloquean.
  const [me, maintenance] = session
    ? await Promise.all([getMe(), kind === 'tenant' && session.kind === 'USER' ? getMaintenance(host) : null])
    : [null, null];
  if (!session || !me) {
    const requested = (await headers()).get('x-pathname') ?? nextPath;
    if (session && hasRetryMark(requested)) redirect(`/bff/auth/logout?next=${encodeURIComponent(stripRetryMark(nextPath))}`);
    // `r=1` ya en el `next` de ida: si el refresh tiene éxito y /me vuelve a dar 401, la segunda pasada cae en la rama de logout.
    redirect(`/bff/auth/refresh?next=${encodeURIComponent(markRetry(stripRetryMark(nextPath)))}`);
  }
  // Nunca a /login (un alumno con el access vencido ya se refrescó arriba): la pantalla vive en /maintenance.
  if (maintenance?.active && me.kind !== 'PLATFORM' && !hasCapability(me, 'tenant:maintenance:bypass')) redirect('/maintenance');
  return { me, access: session.access };
}

/**
 * Function: hasCapability
 *
 * ¿El usuario tiene la capacidad? `platform:*` concede todas.
 *
 * Parameters:
 *
 *    me         - Usuario actual.
 *    capability - Código de capacidad (p. ej. `tenant:maintenance:bypass`).
 */
export function hasCapability(me: MeResponse, capability: string): boolean {
  return me.capabilities.includes(capability) || me.capabilities.includes('platform:*');
}

/**
 * Function: requireCapability
 *
 * Como <requireSession>, y además redirige a `/forbidden` si el usuario no tiene la capacidad (<hasCapability>). Con `load` carga
 * los datos de la página en paralelo con `/me`.
 *
 * Parameters:
 *
 *    nextPath   - Ruta a la que volver tras el refresh.
 *    capability - Capacidad exigida.
 *    load       - Opcional; recibe el token de acceso.
 *
 * Returns:
 *
 *    `{ me, access }` (más `data` con `load`).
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
 * Un 503 `MAINTENANCE` del backend (la institución entró en mantenimiento entre la guardia y la carga de datos) lleva a la pantalla de
 * mantenimiento, como hace `apiFetch` en el cliente, en lugar de caer en error.tsx.
 */
async function redirectOnMaintenance(res: Response): Promise<void> {
  if (res.status !== 503) return;
  const code = await res.clone().json().then((p: unknown) => (p && typeof p === 'object' ? (p as { code?: unknown }).code : null), () => null);
  if (code === 'MAINTENANCE') redirect('/maintenance');
}

/**
 * Function: serverApi
 *
 * Llamada autenticada al backend desde Server Components. Lanza en !ok (las páginas muestran error.tsx); 503 de mantenimiento → `/maintenance`.
 * No usa caché (`no-store`).
 *
 * Parameters:
 *
 *    path   - Ruta del backend con barra inicial.
 *    access - Token de acceso.
 *    init   - Opciones extra de `fetch`.
 *
 * Returns:
 *
 *    El cuerpo JSON.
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
 * Como <serverApi>, pero 403/404 devuelven `null` (el recurso existe sin que el usuario tenga permiso, o no existe).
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
 * Carga en paralelo un recurso principal (`null` = no existe o sin permiso → `notFound()`) y los que dependen de él, en vez de esperar al
 * principal y pedir los demás después (un viaje menos al backend por navegación). Si el principal existe, un fallo de los demás se relanza
 * tal cual (la página cae en error.tsx, como antes); si no existe, los fallos de los demás (404/403 en cascada) se ignoran.
 * Pensada para `requireSession(path, (access) => loadWithPrimary(...))`.
 *
 * Parameters:
 *
 *    primary - Recurso principal; `null` o `undefined` → `notFound()`.
 *    rest    - Resto de promesas.
 *
 * Returns:
 *
 *    `[principal, ...resto]`.
 */
export async function loadWithPrimary<P, R extends unknown[]>(primary: Promise<P | null>, rest: [...{ [K in keyof R]: Promise<R[K]> }]): Promise<[P, ...R]> {
  const [first, ...others] = await Promise.allSettled([primary, ...rest]);
  if (first.status === 'rejected') throw first.reason;
  if (first.value == null) notFound();
  const values = others.map((r) => { if (r.status === 'rejected') throw r.reason; return r.value; }) as unknown as R;
  return [first.value, ...values];
}
