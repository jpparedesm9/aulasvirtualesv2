import { env } from '@/lib/env';
import { readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { buildUpstreamRequest, isAllowedPath, passthroughResponse } from '@/lib/bff/upstream';
import { normalizeHost } from '@/lib/tenant/host';

export const dynamic = 'force-dynamic';

type Ctx = { params: Promise<{ path: string[] }> };

async function handle(req: Request, ctx: Ctx): Promise<Response> {
  const { path: segments } = await ctx.params;
  const path = segments.join('/');
  if (!isAllowedPath(path)) return new Response(null, { status: 404 });
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const host = normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
  const { access } = readSession(req);
  const e = env();
  const upstream = await fetch(buildUpstreamRequest(req, path, { apiBaseUrl: e.API_BASE_URL, host, proxyToken: e.BFF_PROXY_TOKEN, ipHeader: e.CLIENT_IP_HEADER, accessToken: access }));
  return passthroughResponse(upstream);
}

export const GET = handle;
export const POST = handle;
export const PUT = handle;
export const PATCH = handle;
export const DELETE = handle;
