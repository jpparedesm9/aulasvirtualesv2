/**
 * File: route.ts
 *
 * BFF for the mobile app (`/bff/app/...`), the bearer-token twin of the generic browser BFF. It only exists on institution
 * hosts and only reaches the prefixes of <isAllowedAppPath>.
 *
 * About:
 *
 * The only credential it forwards is the `Authorization: Bearer` of the request: it never reads or writes cookies. That is
 * why it has no same-origin check, as there is no ambient credential a third-party site could abuse.
 */
import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import { buildUpstreamRequest, isAllowedAppPath, passthroughResponse } from '@/lib/bff/upstream';
import { hostOf, kindOf, upstreamUnavailable } from '../../auth/_shared';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ path: string[] }> };

/**
 * Function: handle
 *
 * Forwards the request of the app to the backend.
 *
 * Parameters:
 *
 *    req - Request of the app.
 *    ctx - Path segments under `/bff/app/`.
 *
 * Returns:
 *
 *    The backend response, with `Cache-Control: no-store` if the backend set none; 404 on a platform host or outside the
 *    allowed prefixes; 502 if the backend is unreachable.
 */
async function handle(req: Request, ctx: Ctx): Promise<Response> {
  const { path: segments } = await ctx.params;
  if (kindOf(req) === 'PLATFORM' || !isAllowedAppPath(segments.join('/'))) return new Response(null, { status: 404 });
  const accessToken = /^Bearer (.+)$/i.exec(req.headers.get('authorization') ?? '')?.[1];
  const e = env();
  const upstreamReq = buildUpstreamRequest(req, segments.map(encodeURIComponent).join('/'), { apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER, accessToken, extraHeaders: accessHeaders(e) });
  try {
    const res = passthroughResponse(await fetch(upstreamReq));
    if (!res.headers.has('cache-control')) res.headers.set('cache-control', 'no-store');
    return res;
  } catch {
    return upstreamUnavailable(502);
  }
}

export const GET = handle;
export const POST = handle;
export const PUT = handle;
export const PATCH = handle;
export const DELETE = handle;
