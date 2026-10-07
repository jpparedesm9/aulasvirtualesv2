import 'server-only';
import { env } from '@/lib/env';
import { themeTokensSchema } from '@/lib/theme/schema';
import type { ResolvedTheme, TenantInfo } from './types';

export interface BackendInit extends RequestInit {
  /** Host del tenant (normalizado): se envía como X-Forwarded-Host. */
  host: string;
  accessToken?: string | null;
  acceptLanguage?: string | null;
}

/** Llama al backend con las cabeceras de proxy de confianza. Solo servidor. */
export async function fetchBackend(path: string, init: BackendInit): Promise<Response> {
  const { host, accessToken, acceptLanguage, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('X-Forwarded-Host', host);
  if (env().BFF_PROXY_TOKEN) h.set('X-Proxy-Token', env().BFF_PROXY_TOKEN);
  if (accessToken) h.set('Authorization', `Bearer ${accessToken}`);
  if (acceptLanguage) h.set('Accept-Language', acceptLanguage);
  if (!h.has('Accept')) h.set('Accept', 'application/json, application/problem+json');
  return fetch(`${env().API_BASE_URL}${path}`, { ...rest, headers: h });
}

/** Tenant del host, o null si el backend responde 404 (host desconocido). Caché 60 s por host. */
export async function getTenant(host: string): Promise<TenantInfo | null> {
  const res = await fetchBackend('/api/public/tenant', { host, next: { revalidate: 60, tags: [`tenant:${host}`] } });
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`tenant lookup failed: ${res.status}`);
  return (await res.json()) as TenantInfo;
}

/** Tema efectivo del host. Caché 60 s por host; los tokens se validan contra el esquema v2. */
export async function getTheme(host: string): Promise<ResolvedTheme> {
  const res = await fetchBackend('/api/public/theme', { host, next: { revalidate: 60, tags: [`theme:${host}`] } });
  if (!res.ok) throw new Error(`theme lookup failed: ${res.status}`);
  const body = (await res.json()) as ResolvedTheme;
  return { ...body, tokens: themeTokensSchema.parse(body.tokens) };
}
