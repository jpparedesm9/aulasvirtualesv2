import { env } from '@/lib/env';
import { applyCookies, sessionCookies, type TokenResponse } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { passthroughResponse } from '@/lib/bff/upstream';
import { kindOf, postAuth } from '../_shared';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const body = (await req.json().catch(() => null)) as { login?: string; password?: string } | null;
  if (!body?.login || !body?.password) {
    return Response.json({ type: 'about:blank', title: 'VALIDATION', status: 400, code: 'VALIDATION', detail: 'login y password son obligatorios' }, { status: 400, headers: { 'content-type': 'application/problem+json' } });
  }
  const upstream = await postAuth(req, 'auth/login', { login: body.login, password: body.password });
  if (!upstream.ok) return passthroughResponse(upstream);
  const tokens = (await upstream.json()) as TokenResponse;
  const kind = kindOf(req);
  const res = Response.json({ kind }, { headers: { 'cache-control': 'no-store' } });
  return applyCookies(res, sessionCookies(tokens, kind, env().COOKIE_SECURE));
}
