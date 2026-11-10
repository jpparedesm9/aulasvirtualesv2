import { getLocale } from 'next-intl/server';
import { SiteRenderer } from '@/components/site/site-renderer';
import { getDataSaver } from '@/lib/data-saver/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { getSiteHome } from '@/lib/site/server';
import { siteStyleFor } from '@/lib/site/styles';

/** Portada publicada sobre el panel (solo si la institución la muestra a quien ya entró). Un fallo aquí nunca debe romper el panel. */
export async function SignedInHome() {
  const data = await load();
  if (!data) return null;
  const { home, tenant, locale, themeCode, dataSaver } = data;
  // Dentro del marco del aula las secciones a sangre quedan recortadas en una tarjeta.
  return (
    <div className="overflow-hidden rounded-xl ring-1 ring-border-subtle">
      <SiteRenderer content={home.content} locale={locale} defaultLocale={tenant.defaultLocale} assets={home.assets} courses={home.courses} signedIn registrationOpen={false} demoteHeadings style={siteStyleFor(themeCode)} dataSaver={dataSaver.active} />
    </div>
  );
}

async function load() {
  try {
    const { host } = await tenantRequest();
    const tenant = await getTenant(host);
    if (!tenant) return null;
    const [home, locale, theme, dataSaver] = await Promise.all([getSiteHome(host, tenant), getLocale(), getTheme(host).catch(() => null), getDataSaver()]);
    return home.showToSignedIn && home.content ? { home: { ...home, content: home.content }, tenant, locale, themeCode: theme?.themeCode, dataSaver } : null;
  } catch (err) {
    console.error('[site] signed-in home unavailable', err);
    return null;
  }
}
