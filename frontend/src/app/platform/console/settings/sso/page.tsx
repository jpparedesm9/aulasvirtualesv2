import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { SsoSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazySsoForm } from './lazy-sso-form';

export default async function SsoSettingsPage() {
  const t = await getTranslations('platformSso');
  const { data: settings } = await requireSession('/console/settings/sso', (access) => serverApi<SsoSettings>('/api/platform/settings/sso', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazySsoForm initial={settings} />
    </>
  );
}
