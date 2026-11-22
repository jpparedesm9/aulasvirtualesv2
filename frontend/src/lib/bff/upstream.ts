/**
 * File: upstream.ts
 *
 * Reenvío del BFF al backend: lista de rutas permitidas, cabeceras que viajan en cada sentido y cálculo de la IP del cliente.
 * Lo usan los route handlers de `src/app/bff` y algunas rutas de `src/app/api/public`.
 */

/**
 * Constant: ALLOWED
 *
 * Prefijos de `/api/...` que el BFF genérico puede alcanzar (<isAllowedPath>).
 */
const ALLOWED = ['public/', 'auth/', 'tenant/', 'platform/'];
/**
 * Constant: FORWARD_REQUEST_HEADERS
 *
 * Únicas cabeceras del navegador que se copian a la petición hacia el backend. `Authorization`, `Cookie`, `Host` y las de proxy
 * se fijan explícitamente en <buildUpstreamRequest>, nunca se copian.
 */
const FORWARD_REQUEST_HEADERS = ['content-type', 'accept', 'accept-language', 'if-none-match', 'if-match', 'user-agent', 'content-length'];
/**
 * Constant: FORWARD_RESPONSE_HEADERS
 *
 * Únicas cabeceras de la respuesta del backend que llegan al navegador (<passthroughResponse>); `Set-Cookie` no está.
 */
export const FORWARD_RESPONSE_HEADERS = ['content-type', 'etag', 'cache-control', 'location', 'retry-after', 'vary', 'content-disposition'];

/**
 * Function: isAllowedPath
 *
 * Valida el tramo `path` del BFF genérico: sin `..`, sin barra inicial y con uno de los prefijos de <ALLOWED>
 * (`public/`, `auth/`, `tenant/`, `platform/`).
 *
 * Parameters:
 *
 *    path - Ruta bajo `/api/` sin barra inicial.
 *
 * Returns:
 *
 *    `true` si se puede reenviar.
 */
export function isAllowedPath(path: string): boolean {
  if (path.includes('..') || path.startsWith('/')) return false;
  return ALLOWED.some((p) => path.startsWith(p));
}

/**
 * Function: clientIp
 *
 * IP real del cliente según el proxy delante: Caddy añade la IP real al final de XFF; Cloudflare da cf-connecting-ip.
 *
 * Parameters:
 *
 *    req        - Petición entrante.
 *    headerName - Cabecera configurada en `CLIENT_IP_HEADER`.
 *
 * Returns:
 *
 *    La IP, o `''` si la cabecera falta.
 */
export function clientIp(req: Request, headerName: string): string {
  return clientIpFrom(req.headers, headerName);
}

/**
 * Function: clientIpFrom
 *
 * Como <clientIp> sobre las cabeceras de la petición (p. ej. las de `headers()` en un Server Component).
 * Con `x-forwarded-for` toma el ÚLTIMO elemento de la lista (el que añade el proxy de confianza, no el que el cliente pueda falsear);
 * con cualquier otra cabecera toma el primero.
 *
 * Parameters:
 *
 *    headers    - Cabeceras con método `get`.
 *    headerName - Cabecera configurada en `CLIENT_IP_HEADER`.
 *
 * Returns:
 *
 *    La IP, o `''` si la cabecera falta.
 */
export function clientIpFrom(headers: Pick<Headers, 'get'>, headerName: string): string {
  const raw = headers.get(headerName);
  if (!raw) return '';
  const parts = raw.split(',').map((s) => s.trim()).filter(Boolean);
  return headerName === 'x-forwarded-for' ? (parts.at(-1) ?? '') : (parts[0] ?? '');
}

/**
 * Interface: UpstreamOpts
 *
 * Parámetros de <buildUpstreamRequest>.
 *
 * Properties:
 *
 *    apiBaseUrl   - URL base del backend (`API_BASE_URL`).
 *    host         - Host normalizado de la institución (va en `X-Forwarded-Host`).
 *    proxyToken   - `BFF_PROXY_TOKEN`; vacío no envía `X-Proxy-Token`.
 *    ipHeader     - Cabecera de la que sale la IP del cliente (`CLIENT_IP_HEADER`).
 *    accessToken  - Si viene, `Authorization: Bearer`.
 *    extraHeaders - Cabeceras adicionales (p. ej. las de Cloudflare Access), que pisan a las anteriores.
 */
export interface UpstreamOpts {
  apiBaseUrl: string;
  host: string;
  proxyToken: string;
  ipHeader: string;
  accessToken?: string | null;
  extraHeaders?: Record<string, string>;
}

/**
 * Function: buildUpstreamRequest
 *
 * Construye la petición al backend (`{apiBaseUrl}/api/{path}` más la query original) con solo las cabeceras permitidas, la
 * identidad de institución y la IP real del cliente en `X-Forwarded-For`. Con método distinto de GET/HEAD reenvía el cuerpo en
 * streaming (`duplex: 'half'`). No sigue redirecciones (`redirect: 'manual'`).
 *
 * Parameters:
 *
 *    incoming - Petición del navegador.
 *    path     - Ruta bajo `/api/`; quien llama debe haberla validado con <isAllowedPath>.
 *    o        - Ver <UpstreamOpts>.
 *
 * Returns:
 *
 *    La petición lista para `fetch`.
 */
export function buildUpstreamRequest(incoming: Request, path: string, o: UpstreamOpts): Request {
  const search = new URL(incoming.url).search;
  const headers = new Headers();
  for (const name of FORWARD_REQUEST_HEADERS) {
    const v = incoming.headers.get(name);
    if (v) headers.set(name, v);
  }
  headers.set('X-Forwarded-Host', o.host);
  const ip = clientIp(incoming, o.ipHeader);
  if (ip) headers.set('X-Forwarded-For', ip);
  if (o.proxyToken) headers.set('X-Proxy-Token', o.proxyToken);
  if (o.accessToken) headers.set('Authorization', `Bearer ${o.accessToken}`);
  for (const [name, value] of Object.entries(o.extraHeaders ?? {})) headers.set(name, value);
  if (!headers.has('accept')) headers.set('Accept', 'application/json, application/problem+json');
  const method = incoming.method.toUpperCase();
  const hasBody = method !== 'GET' && method !== 'HEAD';
  // credentials 'omit': sin ello undici trata un 401 del backend como reto de autenticación e intenta
  // reenviar el cuerpo (que es un stream sin fuente) y falla con "expected non-null body source".
  const init: RequestInit & { duplex?: 'half' } = { method, headers, redirect: 'manual', credentials: 'omit' };
  if (hasBody) { init.body = incoming.body; init.duplex = 'half'; }
  return new Request(`${o.apiBaseUrl}/api/${path}${search}`, init);
}

/**
 * Function: passthroughResponse
 *
 * Copia status, cuerpo y solo las cabeceras seguras de la respuesta del backend (<FORWARD_RESPONSE_HEADERS>). Las respuestas 204,
 * 205 y 304 salen sin cuerpo.
 *
 * Parameters:
 *
 *    upstream - Respuesta del backend.
 *
 * Returns:
 *
 *    La respuesta para el navegador.
 */
export function passthroughResponse(upstream: Response): Response {
  const headers = new Headers();
  for (const name of FORWARD_RESPONSE_HEADERS) {
    const v = upstream.headers.get(name);
    if (v) headers.set(name, v);
  }
  const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
  return new Response(empty ? null : upstream.body, { status: upstream.status, headers });
}
