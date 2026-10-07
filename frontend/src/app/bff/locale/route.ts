import { env } from '@/lib/env';
import { COOKIE, ONE_YEAR, cookieOptions } from '@/lib/auth/cookies';
import { applyCookies } from '@/lib/auth/session';
import { isLocale } from '@/lib/i18n/locale';
import { assertSameOrigin } from '@/lib/security/csrf';

export const dynamic = 'force-dynamic';

export async function POST(req: Request): Promise<Response> {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  const body = (await req.json().catch(() => null)) as { locale?: unknown } | null;
  if (!body || !isLocale(body.locale)) return new Response(null, { status: 400 });
  return applyCookies(new Response(null, { status: 204 }), [cookieOptions(COOKIE.locale, body.locale, ONE_YEAR, env().COOKIE_SECURE)]);
}
