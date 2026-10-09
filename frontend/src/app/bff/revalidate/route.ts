import { revalidateTag } from 'next/cache';
import { readSession } from '@/lib/auth/session';
import { assertSameOrigin } from '@/lib/security/csrf';
import { normalizeHost } from '@/lib/tenant/host';

export const dynamic = 'force-dynamic';

/**
 * Tras guardar el tema o publicar la portada: invalida la caché de getTheme/getTenant/getSite del host (expiración inmediata: el siguiente
 * `router.refresh()` ya ve el tema nuevo). En Cloudflare sin caché incremental es no-op (caduca a los 60 s).
 * Exige sesión y mismo origen: es una ruta propia del BFF, no pasa por el proxy `[...path]`.
 */
export function POST(req: Request): Response {
  const csrf = assertSameOrigin(req);
  if (csrf) return csrf;
  if (!readSession(req).access) return new Response(null, { status: 401 });
  const host = normalizeHost(req.headers.get('x-tenant-host') ?? req.headers.get('host'));
  revalidateTag(`theme:${host}`, { expire: 0 });
  revalidateTag(`tenant:${host}`, { expire: 0 });
  revalidateTag(`site:${host}`, { expire: 0 });
  return new Response(null, { status: 204 });
}
