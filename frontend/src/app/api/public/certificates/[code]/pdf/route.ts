import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import { buildUpstreamRequest } from '@/lib/bff/upstream';
import { hostOf, upstreamUnavailable } from '@/app/bff/auth/_shared';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ code: string }> };

/**
 * PDF de un certificado vigente por su código (`https://<institución>/api/public/certificates/<código>/pdf`), sin sesión: lo abre quien
 * verifica. Reenvía el GET al backend con el host y el token de proxy; `buildUpstreamRequest` solo copia cabeceras de una lista blanca
 * (nunca `cookie` ni `authorization`). Devuelve estado, cuerpo y `Content-Type`, `Content-Disposition` y `Cache-Control` (`no-store`) y
 * nada más. No registra nada: la URL lleva el código.
 */
export async function GET(req: Request, ctx: Ctx): Promise<Response> {
  const { code } = await ctx.params;
  const e = env();
  const upstreamReq = buildUpstreamRequest(req, `public/certificates/${encodeURIComponent(code)}/pdf`, {
    apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER,
    extraHeaders: { ...accessHeaders(e), Accept: 'application/pdf, application/problem+json;q=0.9, */*;q=0.1' },
  });
  try {
    const upstream = await fetch(upstreamReq);
    const headers = new Headers();
    for (const name of ['content-type', 'content-disposition', 'cache-control']) {
      const v = upstream.headers.get(name);
      if (v) headers.set(name, v);
    }
    const empty = upstream.status === 204 || upstream.status === 205 || upstream.status === 304;
    return new Response(empty ? null : upstream.body, { status: upstream.status, headers });
  } catch {
    return upstreamUnavailable(502);
  }
}
