import { headers } from 'next/headers';
import { redirect } from 'next/navigation';
import { LandingPage } from '@/components/landing/landing-page';
import { getSession } from '@/lib/auth/server';
import { env } from '@/lib/env';
import { getPublicDirectory } from '@/lib/landing/server';
import { platformAccessHref } from '@/lib/platform-access';

export default async function PlatformLandingPage() {
  const { APP_MODE, ADMIN_URL, APP_BASE_DOMAIN } = env();
  if (APP_MODE !== 'public' && (await getSession())?.kind === 'PLATFORM') redirect('/console/tenants');
  const host = (await headers()).get('x-tenant-host') ?? APP_BASE_DOMAIN;
  const directory = await getPublicDirectory(host);
  return (
    <LandingPage
      baseDomain={APP_BASE_DOMAIN}
      directoryEnabled={directory.enabled}
      directory={directory.items}
      accessHref={platformAccessHref(APP_MODE, ADMIN_URL)}
    />
  );
}
