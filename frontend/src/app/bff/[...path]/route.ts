import { env } from '@/lib/env';
import { accessHeaders } from '@/lib/bff/access';
import { readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { buildUpstreamRequest, isAllowedPath, passthroughResponse } from '@/lib/bff/upstream';
import { hostOf, upstreamUnavailable } from '../auth/_shared';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ path: string[] }> };

async function handle(req: Request, ctx: Ctx): Promise<Response> {
  const { path: segments } = await ctx.params;
  const path = segments.join('/');
  if (!isAllowedPath(path)) return new Response(null, { status: 404 });
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const { access } = readSession(req);
  const e = env();
  const upstreamReq = buildUpstreamRequest(req, segments.map(encodeURIComponent).join('/'), { apiBaseUrl: e.API_BASE_URL, host: hostOf(req), proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER, accessToken: access, extraHeaders: accessHeaders(e) });
  try {
    return passthroughResponse(await fetch(upstreamReq));
  } catch {
    return upstreamUnavailable(502);
  }
}

export const GET = handle;
export const POST = handle;
export const PUT = handle;
export const PATCH = handle;
export const DELETE = handle;
