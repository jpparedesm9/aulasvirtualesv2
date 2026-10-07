import { env } from '@/lib/env';
import { buildUpstreamRequest } from '@/lib/bff/upstream';
import { normalizeHost } from '@/lib/tenant/host';

export function hostOf(req: Request): string {
  return normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
}

export function kindOf(req: Request): 'USER' | 'PLATFORM' {
  return req.headers.get('x-tenant-kind') === 'platform' ? 'PLATFORM' : 'USER';
}

/** POST JSON al backend con cabeceras de proxy; nunca reenvía cookies ni Authorization del navegador. */
export async function postAuth(req: Request, path: string, body: unknown): Promise<Response> {
  const e = env();
  const headers: Record<string, string> = { 'content-type': 'application/json' };
  for (const name of ['accept-language', 'user-agent', e.CLIENT_IP_HEADER]) {
    const v = req.headers.get(name);
    if (v) headers[name] = v;
  }
  const synthetic = new Request(req.url, { method: 'POST', headers, body: JSON.stringify(body) });
  return fetch(buildUpstreamRequest(synthetic, path, { apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER }));
}

/** `next` seguro: solo rutas relativas del mismo host. */
export function safeNext(raw: string | null): string {
  if (!raw) return '/';
  if (!raw.startsWith('/') || raw.startsWith('//') || raw.startsWith('/\\')) return '/';
  return raw;
}

/**
 * Origen público de la petición para construir redirecciones absolutas. `req.url` refleja el origen interno
 * de Next (p. ej. localhost:3000) y no el host del tenant, así que se usa `Host` + `X-Forwarded-Proto`.
 */
export function originOf(req: Request): string {
  const url = new URL(req.url);
  const host = req.headers.get('host');
  const fwd = req.headers.get('x-forwarded-proto')?.split(',')[0]?.trim().toLowerCase();
  const proto = fwd === 'http' || fwd === 'https' ? fwd : url.protocol.replace(':', '');
  if (!host) return url.origin;
  try {
    return new URL(`${proto}://${host}`).origin;
  } catch {
    return url.origin;
  }
}
