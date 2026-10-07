import { env } from '@/lib/env';
import { applyCookies, clearSessionCookies, readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { postAuth } from '../_shared';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const { refresh } = readSession(req);
  if (refresh) await postAuth(req, 'auth/logout', { refreshToken: refresh }).catch(() => undefined);
  return applyCookies(new Response(null, { status: 204 }), clearSessionCookies(env().COOKIE_SECURE));
}
