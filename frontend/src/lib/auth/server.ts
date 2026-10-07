import 'server-only';
import { cache } from 'react';
import { cookies, headers } from 'next/headers';
import { redirect } from 'next/navigation';
import { COOKIE } from './cookies';
import { isExpired } from './jwt';
import { hasRetryMark, stripRetryMark } from './retry-mark';
import { fetchBackend } from '@/lib/tenant/server';
import { tenantRequest } from '@/lib/tenant/request';
import type { MeResponse } from '@/lib/tenant/types';

export async function getSession(): Promise<{ access: string; kind: 'USER' | 'PLATFORM' } | null> {
  const c = await cookies();
  const access = c.get(COOKIE.access)?.value;
  const kind = c.get(COOKIE.kind)?.value;
  if (!access || isExpired(access) || (kind !== 'USER' && kind !== 'PLATFORM')) return null;
  return { access, kind };
}

/** /me del usuario actual, una vez por petición. */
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
 * Sin sesión válida (o /me rechazado) → /bff/auth/refresh?next=: rota el refresh token y vuelve a `next`, o cae en /login.
 * Si el refresh fue rechazado (TOKEN_INVALID) el BFF vuelve con `r=1`: si /me sigue dando 401 (usuario suspendido/borrado),
 * refrescar de nuevo sería un bucle y se cierra la sesión por /bff/auth/logout?next=.
 */
export async function requireSession(nextPath: string): Promise<{ me: MeResponse; access: string }> {
  const session = await getSession();
  const me = session ? await getMe() : null;
  if (!session || !me) {
    const requested = (await headers()).get('x-pathname') ?? nextPath;
    if (session && hasRetryMark(requested)) redirect(`/bff/auth/logout?next=${encodeURIComponent(stripRetryMark(nextPath))}`);
    redirect(`/bff/auth/refresh?next=${encodeURIComponent(stripRetryMark(nextPath))}`);
  }
  return { me, access: session.access };
}

export function hasCapability(me: MeResponse, capability: string): boolean {
  return me.capabilities.includes(capability) || me.capabilities.includes('platform:*');
}

export async function requireCapability(nextPath: string, capability: string): Promise<{ me: MeResponse; access: string }> {
  const s = await requireSession(nextPath);
  if (!hasCapability(s.me, capability)) redirect('/forbidden');
  return s;
}

/** Llamada autenticada al backend desde Server Components. Lanza en !ok (las páginas muestran error.tsx). */
export async function serverApi<T>(path: string, access: string, init: RequestInit = {}): Promise<T> {
  const { host } = await tenantRequest();
  const res = await fetchBackend(path, { host, accessToken: access, cache: 'no-store', ...init });
  if (!res.ok) throw new Error(`${path} → ${res.status}`);
  return (await res.json()) as T;
}
