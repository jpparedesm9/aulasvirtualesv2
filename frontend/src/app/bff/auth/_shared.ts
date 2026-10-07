import { env } from '@/lib/env';
import { buildUpstreamRequest } from '@/lib/bff/upstream';
import { normalizeHost } from '@/lib/tenant/host';

export function hostOf(req: Request): string {
  return normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
}

export function kindOf(req: Request): 'USER' | 'PLATFORM' {
  return req.headers.get('x-tenant-kind') === 'platform' ? 'PLATFORM' : 'USER';
}

export function upstreamUnavailable(status: 502 | 503 = 503): Response {
  return new Response(JSON.stringify({ type: 'about:blank', title: 'UPSTREAM_UNAVAILABLE', status, code: 'UPSTREAM_UNAVAILABLE', detail: 'El servicio no está disponible. Inténtalo de nuevo en unos instantes.' }), {
    status, headers: { 'content-type': 'application/problem+json', 'cache-control': 'no-store' },
  });
}

/**
 * POST JSON al backend con cabeceras de proxy; nunca reenvía cookies, Authorization ni query string del navegador.
 * Puede lanzar si el backend no responde (quien llama decide qué hacer).
 */
export async function postAuth(req: Request, path: string, body: unknown): Promise<Response> {
  const e = env();
  const headers: Record<string, string> = { 'content-type': 'application/json' };
  for (const name of ['accept-language', 'user-agent', e.CLIENT_IP_HEADER]) {
    const v = req.headers.get(name);
    if (v) headers[name] = v;
  }
  const synthetic = new Request(`${new URL(req.url).origin}/`, { method: 'POST', headers, body: JSON.stringify(body) });
  return fetch(buildUpstreamRequest(synthetic, path, { apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER }));
}

/**
 * `next` seguro: solo ruta relativa del mismo host. Se rechazan controles/espacios y `\` (el parser WHATWG
 * elimina TAB/LF/CR y trata `\` como `/`) y se revalida el origen tras parsear.
 */
export function safeNext(raw: string | null): string {
  if (!raw || !raw.startsWith('/') || raw.startsWith('//') || /[\x00-\x20\\]/.test(raw)) return '/';
  try {
    const u = new URL(raw, 'http://x');
    if (u.origin !== 'http://x') return '/';
    const out = u.pathname + u.search + u.hash;
    // El parser colapsa los dot-segments pero conserva los vacíos: `/.//evil.com` -> `//evil.com` (protocol-relative).
    if (!u.pathname.startsWith('/') || u.pathname.startsWith('//') || out.startsWith('//') || out.startsWith('/\\')) return '/';
    return out;
  } catch {
    return '/';
  }
}
