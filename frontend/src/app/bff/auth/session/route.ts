import { readSession } from '@/lib/auth/session';
import { decodeJwtExp } from '@/lib/auth/jwt';

export const dynamic = 'force-dynamic';

export function GET(req: Request): Response {
  const { access, kind } = readSession(req);
  const exp = access ? decodeJwtExp(access) : null;
  const authenticated = kind !== null && exp !== null && exp > Math.floor(Date.now() / 1000);
  return Response.json({ authenticated, kind: authenticated ? kind : null, exp: authenticated ? exp : null }, { headers: { 'cache-control': 'no-store' } });
}
