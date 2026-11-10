import { getLocale, getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { Brand } from '@/components/app/brand';
import { SiteRenderer, blockAnchor } from '@/components/site/site-renderer';
import { Link } from '@/components/ui';
import { getDataSaver } from '@/lib/data-saver/server';
import { getPublicMembership } from '@/lib/membership/server';
import { defaultHome } from '@/lib/site/default-home';
import { homeNav } from '@/lib/site/nav';
import { getSiteHome } from '@/lib/site/server';
import { siteStyleFor } from '@/lib/site/styles';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import type { TenantInfo } from '@/lib/tenant/types';
import type { SiteHomeResponse } from '@/lib/site/types';

/** Si la portada no se puede leer (backend caído, 5xx), la puerta de entrada muestra la portada de ejemplo en vez de la página de error. */
async function loadHome(host: string, tenant: TenantInfo): Promise<Pick<SiteHomeResponse, 'content' | 'assets' | 'courses'>> {
  try {
    return await getSiteHome(host, tenant);
  } catch (err) {
    console.error('[site] public home unavailable for host', host, err);
    return { content: null, assets: {}, courses: [] };
  }
}

/**
 * Portada para visitantes: cabecera fija con la marca, el menú de secciones y «Ingresar», y el documento publicado a ancho completo. Sin
 * nada publicado se muestra la portada completa de ejemplo con el diseño del tema, la misma de la que parte el editor.
 */
export async function PublicHome() {
  const { host } = await tenantRequest();
  const tenant = await getTenant(host);
  if (!tenant) notFound();
  const [theme, home, locale, td, tc, tn, membership, dataSaver] = await Promise.all([
    getTheme(host), loadHome(host, tenant), getLocale(), getTranslations('site.default'), getTranslations('common'), getTranslations('site.nav'),
    getPublicMembership(host), getDataSaver(),
  ]);
  const style = siteStyleFor(theme.themeCode);
  const content = home.content ?? defaultHome(tenant.name, { defaultLocale: tenant.defaultLocale, locales: tenant.supportedLocales, style });
  const nav = homeNav(content, locale, tenant.defaultLocale, (key) => tn(key), blockAnchor);
  return (
    <div className="min-h-dvh bg-bg-app">
      <a href="#main" className="sr-only focus:not-sr-only focus:absolute focus:left-6 focus:top-6 focus:z-50 focus:rounded-md focus:bg-bg-surface focus:px-6 focus:py-4 focus:text-sm focus:focus-ring">{tc('skipToContent')}</a>
      <header className="sticky top-0 z-40 border-b border-border-subtle bg-bg-app/90 backdrop-blur-md">
        <div className="mx-auto flex h-[4.25rem] w-full max-w-[74rem] items-center justify-between gap-8 px-6 md:px-9">
          <Brand name={tenant.name} logoUrl={theme.logoUrl} size={34} href="/" title={tc('goHome')} className="[&>span:last-child]:text-base" />
          <div className="flex items-center gap-8">
            {nav.length > 0 ? (
              <nav aria-label={tn('label')} className="hidden lg:block">
                <ul className="flex items-center gap-8 text-sm font-medium">
                  {nav.map((item) => <li key={item.href}><a href={item.href} className="rounded-sm text-fg-default hover:text-fg-link focus-visible:focus-ring">{item.label}</a></li>)}
                </ul>
              </nav>
            ) : null}
            <Link href="/login" variant="button" buttonVariant="primary">{td('signIn')}</Link>
          </div>
        </div>
      </header>
      <main id="main">
        <SiteRenderer content={content} locale={locale} defaultLocale={tenant.defaultLocale} assets={home.assets} courses={home.courses} signedIn={false} registrationOpen={membership?.enabled === true} membership={membership} pageTitle={tenant.name} style={style} dataSaver={dataSaver.active} />
      </main>
    </div>
  );
}
