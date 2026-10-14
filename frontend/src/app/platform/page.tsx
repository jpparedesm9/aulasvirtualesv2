import type { Metadata } from 'next';
import { headers } from 'next/headers';
import { redirect } from 'next/navigation';
import { getLocale, getTranslations } from 'next-intl/server';
import { LandingPage } from '@/components/landing/landing-page';
import { getSession } from '@/lib/auth/server';
import { env } from '@/lib/env';
import { getPublicDirectory, getPublicPlans } from '@/lib/landing/server';
import { platformAccessHref } from '@/lib/platform-access';

export async function generateMetadata(): Promise<Metadata> {
  const t = await getTranslations('landing');
  const title = t('metaTitle');
  const description = t('metaDescription');
  return { title, description, openGraph: { title, description, type: 'website', siteName: 'Aulas Virtuales' }, twitter: { card: 'summary', title, description } };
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
