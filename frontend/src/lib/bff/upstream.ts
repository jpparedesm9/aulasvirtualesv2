/**
 * File: upstream.ts
 *
 * BFF forwarding to the backend: allowed-path list, headers that travel in each direction and client IP computation.
 * Used by the route handlers in `src/app/bff` and some routes in `src/app/api/public`.
 */

/**
 * Constant: ALLOWED
 *
 * `/api/...` prefixes that the generic BFF can reach (<isAllowedPath>).
 */
const ALLOWED = ['public/', 'auth/', 'tenant/', 'platform/'];
/**
 * Constant: FORWARD_REQUEST_HEADERS
 *
 * The only browser headers copied to the request towards the backend. `Authorization`, `Cookie`, `Host` and the proxy ones
 * are set explicitly in <buildUpstreamRequest>, never copied.
 */
const FORWARD_REQUEST_HEADERS = ['content-type', 'accept', 'accept-language', 'if-none-match', 'if-match', 'user-agent', 'content-length'];
/**
 * Constant: FORWARD_RESPONSE_HEADERS
 *
 * The only backend response headers that reach the browser (<passthroughResponse>); `Set-Cookie` is not among them.
 */
export const FORWARD_RESPONSE_HEADERS = ['content-type', 'etag', 'cache-control', 'location', 'retry-after', 'vary', 'content-disposition'];

/**
 * Function: isAllowedPath
 *
 * Validates the `path` segment of the generic BFF: no `..`, no leading slash and with one of the <ALLOWED> prefixes
 * (`public/`, `auth/`, `tenant/`, `platform/`).
 *
 * Parameters:
 *
 *    path - Path under `/api/` without a leading slash.
 *
 * Returns:
 *
 *    `true` if it can be forwarded.
 */
export function isAllowedPath(path: string): boolean {
  if (path.includes('..') || path.startsWith('/')) return false;
  return ALLOWED.some((p) => path.startsWith(p));
}

/**
 * Function: isAllowedAppPath
 *
 * Like <isAllowedPath> for the mobile app route (`/bff/app/...`), which never reaches `platform/`.
 *
 * Parameters:
 *
 *    path - Path under `/api/` without a leading slash.
 *
 * Returns:
 *
 *    `true` if it can be forwarded.
 */
export function isAllowedAppPath(path: string): boolean {
  return isAllowedPath(path) && !path.startsWith('platform/');
}

/**
 * Function: clientIp
 *
 * Real client IP according to the proxy in front: Caddy appends the real IP at the end of XFF; Cloudflare provides cf-connecting-ip.
 *
 * Parameters:
 *
 *    req        - Incoming request.
 *    headerName - Header configured in `CLIENT_IP_HEADER`.
 *
 * Returns:
 *
 *    The IP, or `''` if the header is missing.
 */
export function clientIp(req: Request, headerName: string): string {
  return clientIpFrom(req.headers, headerName);
}

/**
 * Function: clientIpFrom
 *
 * Like <clientIp> over the request headers (e.g. those of `headers()` in a Server Component).
 * With `x-forwarded-for` it takes the LAST element of the list (the one added by the trusted proxy, not one the client could forge);
 * with any other header it takes the first.
 *
 * Parameters:
 *
 *    headers    - Headers with a `get` method.
 *    headerName - Header configured in `CLIENT_IP_HEADER`.
 *
 * Returns:
 *
 *    The IP, or `''` if the header is missing.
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
 * Parameters of <buildUpstreamRequest>.
 *
 * Properties:
 *
 *    apiBaseUrl   - Backend base URL (`API_BASE_URL`).
 *    host         - Normalized host of the institution (goes in `X-Forwarded-Host`).
 *    proxyToken   - `BFF_PROXY_TOKEN`; empty does not send `X-Proxy-Token`.
 *    ipHeader     - Header the client IP comes from (`CLIENT_IP_HEADER`).
 *    accessToken  - If present, `Authorization: Bearer`.
 *    extraHeaders - Additional headers (e.g. those of Cloudflare Access), which override the previous ones.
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
 * Builds the request to the backend (`{apiBaseUrl}/api/{path}` plus the original query) with only the allowed headers, the
 * institution identity and the real client IP in `X-Forwarded-For`. With a method other than GET/HEAD it forwards the body
 * streaming (`duplex: 'half'`). It does not follow redirects (`redirect: 'manual'`).
 *
 * Parameters:
 *
 *    incoming - Browser request.
 *    path     - Path under `/api/`; the caller must have validated it with <isAllowedPath>.
 *    o        - See <UpstreamOpts>.
 *
 * Returns:
 *
 *    The request ready for `fetch`.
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
  // credentials 'omit': without it undici treats a backend 401 as an authentication challenge and tries to
  // resend the body (which is a stream with no source) and fails with "expected non-null body source".
  const init: RequestInit & { duplex?: 'half' } = { method, headers, redirect: 'manual', credentials: 'omit' };
  if (hasBody) { init.body = incoming.body; init.duplex = 'half'; }
  return new Request(`${o.apiBaseUrl}/api/${path}${search}`, init);
}

/**
 * Function: passthroughResponse
 *
 * Copies status, body and only the safe headers of the backend response (<FORWARD_RESPONSE_HEADERS>). 204,
 * 205 and 304 responses go out without a body.
 *
 * Parameters:
 *
 *    upstream - Backend response.
 *
 * Returns:
 *
 *    The response for the browser.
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
