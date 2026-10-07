import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { buildThemeCss } from '@/lib/theme/css';

export const dynamic = 'force-dynamic';

const HEADERS = { 'content-type': 'text/css; charset=utf-8' } as const;

/**
 * Tema del host como hoja de estilos externa del mismo origen (`style-src 'self'`): al no llevar nonce sobrevive a
 * `router.refresh()`. El `?v=<version>` del <link> rompe la caché del navegador tras guardar el tema.
 * Plataforma / host desconocido / backend caído → `:root{}` (aplican las variables por defecto de tailwind.css).
 */
export async function GET(req: Request): Promise<Response> {
  const { host, kind } = await tenantRequest();
  if (kind === 'platform') return new Response(':root{}', { headers: { ...HEADERS, 'cache-control': 'public, max-age=60, must-revalidate' } });
  try {
    const tenant = await getTenant(host);
    if (!tenant) return new Response(':root{}', { headers: { ...HEADERS, 'cache-control': 'no-store' } });
    const theme = await getTheme(host);
    const etag = `"${theme.themeCode}-${theme.version}"`;
    const headers = { ...HEADERS, 'cache-control': 'public, max-age=60, must-revalidate', etag };
    if (req.headers.get('if-none-match') === etag) return new Response(null, { status: 304, headers: { 'cache-control': headers['cache-control'], etag } });
    return new Response(buildThemeCss(theme), { headers });
  } catch (err) {
    console.error('[theme.css] theme unavailable', err);
    return new Response(':root{}', { headers: { ...HEADERS, 'cache-control': 'no-store' } });
  }
}
