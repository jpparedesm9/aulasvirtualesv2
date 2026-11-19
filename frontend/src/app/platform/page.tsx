import type { Metadata } from 'next';
import { headers } from 'next/headers';
import { redirect } from 'next/navigation';
import { getLocale, getTranslations } from 'next-intl/server';
import { LandingPage } from '@/components/landing/landing-page';
import { getSession } from '@/lib/auth/server';
import { env } from '@/lib/env';
import { getPublicDirectory, getPublicPlans } from '@/lib/landing/server';
import { platformAccessHref } from '@/lib/platform-access';

/**
 * Metadatos de la landing en el idioma de la persona (título y descripción salen de `messages/*.json`). La canónica y la URL de Open Graph
 * apuntan al dominio principal real; en desarrollo (`localhost`) se omiten para no publicar una dirección que no existe. No hay `sitemap.xml`
 * ni `robots.txt`: la app sirve el apex y los campus de cada institución desde las mismas rutas, y esos archivos tendrían que decidir por host.
 */
export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('landing');
  const locale = await getLocale();
  const title = t('metaTitle');
  const description = t('metaDescription');
  const { APP_BASE_DOMAIN } = env();
  const url = APP_BASE_DOMAIN === 'localhost' ? undefined : `https://${APP_BASE_DOMAIN}`;
  return {
    title,
    description,
    ...(url ? { alternates: { canonical: url } } : {}),
    openGraph: { title, description, type: 'website', siteName: 'AulasVirtuales', locale: locale === 'en' ? 'en_US' : 'es_LA', ...(url ? { url } : {}) },
    twitter: { card: 'summary', title, description },
  };
}

export default async function PlatformLandingPage() {
  const { APP_MODE, ADMIN_URL, APP_BASE_DOMAIN } = env();
  if (APP_MODE !== 'public' && (await getSession())?.kind === 'PLATFORM') redirect('/console/tenants');
  const host = (await headers()).get('x-tenant-host') ?? APP_BASE_DOMAIN;
  const [directory, plans, locale] = await Promise.all([getPublicDirectory(host), getPublicPlans(host), getLocale()]);
  return (
    <LandingPage
      baseDomain={APP_BASE_DOMAIN}
      directory={directory}
      plans={plans}
      locale={locale}
      accessHref={platformAccessHref(APP_MODE, ADMIN_URL)}
    />
  );
}
