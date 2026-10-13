import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { Brand } from '@/components/app/brand';
import { SiteRenderer } from '@/components/site/site-renderer';
import { Link } from '@/components/ui';
import { defaultHome } from '@/lib/site/default-home';
import { getSiteHome } from '@/lib/site/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import type { TenantInfo } from '@/lib/tenant/types';
import type { SiteHomeResponse } from '@/lib/site/types';

/** Si la portada no se puede leer (backend caído, 5xx), la puerta de entrada muestra el héroe por defecto en vez de la página de error. */
async function loadHome(host: string, tenant: TenantInfo): Promise<Pick<SiteHomeResponse, 'content' | 'assets' | 'courses'>> {
  try {
    return await getSiteHome(host, tenant);
  } catch (err) {
    console.error('[site] public home unavailable for host', host, err);
    return { content: null, assets: {}, courses: [] };
  }
}

/** Portada para visitantes: cabecera mínima con la marca y «Ingresar», y el documento publicado (o el héroe por defecto). */
export async function PublicHome() {
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  const [theme, home, locale, td, tc] = await Promise.all([
    getTheme(host), loadHome(host, tenant), getLocale(), getTranslations('site.default'), getTranslations('common'),
  ]);
  const content = home.content ?? defaultHome(tenant.name, (key) => td(key), locale);
  return (
    <div className="min-h-dvh bg-bg-app">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{tc('skipToContent')}</a>
      <header className="flex items-center justify-between gap-4 border-b border-border-subtle px-6 py-4">
        <Brand name={tenant.name} logoUrl={theme.logoUrl} href="/" title={tc('goHome')} />
        <Link href="/login">{td('signIn')}</Link>
      </header>
      <main id="main" className="mx-auto w-full max-w-6xl px-6 py-9">
        <SiteRenderer content={content} locale={locale} defaultLocale={tenant.defaultLocale} assets={home.assets} courses={home.courses} signedIn={false} registrationOpen={false} pageTitle={tenant.name} />
      </main>
    </div>
  );
}
