const ALLOWED = ['public/', 'auth/', 'tenant/', 'platform/'];
const FORWARD_REQUEST_HEADERS = ['content-type', 'accept', 'accept-language', 'if-none-match', 'if-match', 'user-agent', 'content-length'];
export const FORWARD_RESPONSE_HEADERS = ['content-type', 'etag', 'cache-control', 'location', 'retry-after', 'vary', 'content-disposition'];

export function isAllowedPath(path: string): boolean {
  if (path.includes('..') || path.startsWith('/')) return false;
  return ALLOWED.some((p) => path.startsWith(p));
}

/** IP real del cliente según el proxy delante: Caddy añade la IP real al final de XFF; Cloudflare da cf-connecting-ip. */
export function clientIp(req: Request, headerName: string): string {
  return clientIpFrom(req.headers, headerName);
}

/** {@link clientIp} sobre las cabeceras de la petición (p. ej. las de `headers()` en un Server Component). */
export function clientIpFrom(headers: Pick<Headers, 'get'>, headerName: string): string {
  const raw = headers.get(headerName);
  if (!raw) return '';
  const parts = raw.split(',').map((s) => s.trim()).filter(Boolean);
  return headerName === 'x-forwarded-for' ? (parts.at(-1) ?? '') : (parts[0] ?? '');
}

export interface UpstreamOpts {
  apiBaseUrl: string;
  host: string;
  proxyToken: string;
  ipHeader: string;
  accessToken?: string | null;
  extraHeaders?: Record<string, string>;
}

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

/** Copia status, cuerpo y solo las cabeceras seguras de la respuesta del backend. */
export function passthroughResponse(upstream: Response): Response {
  const headers = new Headers();
  for (const name of FORWARD_RESPONSE_HEADERS) {
    const v = upstream.headers.get(name);
    if (v) headers.set(name, v);
  }
  const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
  return new Response(empty ? null : upstream.body, { status: upstream.status, headers });
}
