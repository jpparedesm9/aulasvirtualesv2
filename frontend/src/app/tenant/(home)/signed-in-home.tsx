import { getLocale } from 'next-intl/server';
import { SiteRenderer } from '@/components/site/site-renderer';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { getSiteHome } from '@/lib/site/server';

/** Portada publicada sobre el panel (solo si la institución la muestra a quien ya entró). Un fallo aquí nunca debe romper el panel. */
export async function SignedInHome() {
  const data = await load();
  if (!data) return null;
  const { home, tenant, locale } = data;
  return <SiteRenderer content={home.content} locale={locale} defaultLocale={tenant.defaultLocale} assets={home.assets} courses={home.courses} signedIn registrationOpen={false} demoteHeadings />;
}

async function load() {
  try {
    const { host } = await tenantRequest();
    const tenant = await getTenant(host);
    if (!tenant) return null;
    const [home, locale] = await Promise.all([getSiteHome(host, tenant), getLocale()]);
    return home.showToSignedIn && home.content ? { home: { ...home, content: home.content }, tenant, locale } : null;
  } catch (err) {
    console.error('[site] signed-in home unavailable', err);
    return null;
  }
}
