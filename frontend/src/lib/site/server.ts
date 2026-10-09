import 'server-only';
import { fetchBackend } from '@/lib/tenant/server';
import { createSiteContentSchema } from './schema';
import type { SiteContent, SiteHomeResponse } from './types';

/**
 * Portada publicada del host (o `content: null`). Caché 60 s por host, invalidable con la etiqueta `site:<host>`.
 * El documento se valida con el esquema del tenant: si no lo cumple se registra y se trata como «sin portada», de modo que
 * un documento defectuoso nunca rompe `/`. Un fallo del backend lanza (como getTenant).
 */
export async function getSiteHome(host: string, tenant: { defaultLocale: string; supportedLocales: readonly string[] }): Promise<SiteHomeResponse> {
  const res = await fetchBackend('/api/public/site/home', { host, next: { revalidate: 60, tags: [`site:${host}`] } });
  if (!res.ok) throw new Error(`site home lookup failed: ${res.status}`);
  const body = (await res.json()) as SiteHomeResponse;
  if (body.content == null) return { ...body, content: null };
  const locales = tenant.supportedLocales.includes(tenant.defaultLocale) ? tenant.supportedLocales : [...tenant.supportedLocales, tenant.defaultLocale];
  const parsed = createSiteContentSchema({ defaultLocale: tenant.defaultLocale, locales }).safeParse(body.content);
  if (parsed.success) return { ...body, content: parsed.data as SiteContent };
  console.error('[site] invalid home content for host', host, parsed.error.issues);
  return { ...body, content: null };
}
