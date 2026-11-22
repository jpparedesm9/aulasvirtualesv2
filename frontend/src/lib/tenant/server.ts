import 'server-only';
import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import aulasTokens from '@/lib/theme/fixtures/aulas.json';
import { themeTokensSchema } from '@/lib/theme/schema';
import type { ResolvedTheme, TenantInfo } from './types';

/**
 * File: server.ts
 *
 * Server access to the backend with the institution identity (host) and the trusted proxy, plus the cached reading of the
 * tenant and its theme. Server only.
 */

/**
 * Interface: BackendInit
 *
 * Options of <fetchBackend>: those of `RequestInit` plus the institution host and, optionally, the access token and the language.
 *
 * Properties:
 *
 *    host           - Tenant host (normalized): sent as X-Forwarded-Host.
 *    accessToken    - If present, sent as `Authorization: Bearer`.
 *    acceptLanguage - If present, sent as `Accept-Language`.
 */
export interface BackendInit extends RequestInit {
  /** Tenant host (normalized): sent as X-Forwarded-Host. */
  host: string;
  accessToken?: string | null;
  acceptLanguage?: string | null;
}

/**
 * Function: fetchBackend
 *
 * Calls the backend with the trusted proxy headers. Server only.
 *
 * Adds `X-Forwarded-Host` (so the backend resolves the institution), `X-Proxy-Token` (if `BFF_PROXY_TOKEN` is not empty), the
 * Cloudflare Access service token headers (<accessHeaders>) and `Accept: application/json, application/problem+json` if
 * the caller did not set `Accept`.
 *
 * Parameters:
 *
 *    path - Backend path with a leading slash (`API_BASE_URL` is prepended).
 *    init - See <BackendInit>.
 *
 * Returns:
 *
 *    The raw response; it does not throw on HTTP statuses.
 */
export async function fetchBackend(path: string, init: BackendInit): Promise<Response> {
  const { host, accessToken, acceptLanguage, headers, ...rest } = init;
  const h = new Headers(headers);
  h.set('X-Forwarded-Host', host);
  if (env().BFF_PROXY_TOKEN) h.set('X-Proxy-Token', env().BFF_PROXY_TOKEN);
  for (const [name, value] of Object.entries(accessHeaders(env()))) h.set(name, value);
  if (accessToken) h.set('Authorization', `Bearer ${accessToken}`);
  if (acceptLanguage) h.set('Accept-Language', acceptLanguage);
  if (!h.has('Accept')) h.set('Accept', 'application/json, application/problem+json');
  return fetch(`${env().API_BASE_URL}${path}`, { ...rest, headers: h });
}

/**
 * Function: getTenant
 *
 * Tenant of the host, or null if the backend answers 404 (unknown host). Cached 60 s per host (tag `tenant:<host>`).
 *
 * Parameters:
 *
 *    host - Normalized host.
 *
 * Returns:
 *
 *    <TenantInfo> or `null`. Throws if the backend answers another error.
 */
export async function getTenant(host: string): Promise<TenantInfo | null> {
  const res = await fetchBackend('/api/public/tenant', { host, next: { revalidate: 60, tags: [`tenant:${host}`] } });
  if (res.status === 404) return null;
  if (!res.ok) throw new Error(`tenant lookup failed: ${res.status}`);
  return (await res.json()) as TenantInfo;
}

/**
 * Function: getTheme
 *
 * Effective theme of the host. Cached 60 s per host; the tokens are validated against the v2 schema. If they do not comply (e.g. a tenant prior
 * to V7 that keeps overrides of the v1 vocabulary and the backend merges them with the v2 tokens) the error is logged and the
 * tokens of the `aulas` reference theme are used: the app keeps rendering and the administrator can go to /admin/theme to fix it.
 * The cache tag is `theme:<host>`.
 *
 * Parameters:
 *
 *    host - Normalized host.
 *
 * Returns:
 *
 *    <ResolvedTheme>; throws if the backend does not answer ok.
 */
export async function getTheme(host: string): Promise<ResolvedTheme> {
  const res = await fetchBackend('/api/public/theme', { host, next: { revalidate: 60, tags: [`theme:${host}`] } });
  if (!res.ok) throw new Error(`theme lookup failed: ${res.status}`);
  const body = (await res.json()) as ResolvedTheme;
  const parsed = themeTokensSchema.safeParse(body.tokens);
  if (parsed.success) return { ...body, tokens: parsed.data };
  console.error('[theme] invalid tokens for host', host, parsed.error.issues);
  return { ...body, tokens: themeTokensSchema.parse(aulasTokens) };
}
