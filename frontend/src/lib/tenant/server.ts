import 'server-only';
import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import aulasTokens from '@/lib/theme/fixtures/aulas.json';
import { themeTokensSchema } from '@/lib/theme/schema';
import type { ResolvedTheme, TenantInfo } from './types';

/**
 * File: server.ts
 *
 * Acceso del servidor al backend con la identidad de institución (host) y el proxy de confianza, más la lectura cacheada del
 * tenant y su tema. Solo servidor.
 */

/**
 * Interface: BackendInit
 *
 * Opciones de <fetchBackend>: las de `RequestInit` más el host de la institución y, opcionalmente, el token de acceso y el idioma.
 *
 * Properties:
 *
 *    host           - Host del tenant (normalizado): se envía como X-Forwarded-Host.
 *    accessToken    - Si viene, se envía como `Authorization: Bearer`.
 *    acceptLanguage - Si viene, se envía como `Accept-Language`.
 */
export interface BackendInit extends RequestInit {
  /** Host del tenant (normalizado): se envía como X-Forwarded-Host. */
  host: string;
  accessToken?: string | null;
  acceptLanguage?: string | null;
}

/**
 * Function: fetchBackend
 *
 * Llama al backend con las cabeceras de proxy de confianza. Solo servidor.
 *
 * Añade `X-Forwarded-Host` (así el backend resuelve la institución), `X-Proxy-Token` (si `BFF_PROXY_TOKEN` no está vacío), las
 * cabeceras del service token de Cloudflare Access (<accessHeaders>) y `Accept: application/json, application/problem+json` si
 * quien llama no fijó `Accept`.
 *
 * Parameters:
 *
 *    path - Ruta del backend con barra inicial (se antepone `API_BASE_URL`).
 *    init - Ver <BackendInit>.
 *
 * Returns:
 *
 *    La respuesta cruda; no lanza por estados HTTP.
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
 * Tenant del host, o null si el backend responde 404 (host desconocido). Caché 60 s por host (etiqueta `tenant:<host>`).
 *
 * Parameters:
 *
 *    host - Host normalizado.
 *
 * Returns:
 *
 *    <TenantInfo> o `null`. Lanza si el backend responde otro error.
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
 * Tema efectivo del host. Caché 60 s por host; los tokens se validan contra el esquema v2. Si no lo cumplen (p. ej. un tenant previo
 * a V7 que conserva overrides del vocabulario v1 y el backend los fusiona con los tokens v2) se registra el error y se usan los
 * tokens del tema de referencia `aulas`: la app sigue renderizando y el administrador puede entrar a /admin/theme a corregirlo.
 * La etiqueta de caché es `theme:<host>`.
 *
 * Parameters:
 *
 *    host - Host normalizado.
 *
 * Returns:
 *
 *    <ResolvedTheme>; lanza si el backend no responde ok.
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
