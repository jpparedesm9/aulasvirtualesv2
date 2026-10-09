import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BunnySettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyBunnyForm } from './lazy-bunny-form';

export default async function BunnySettingsPage() {
  const t = await getTranslations('platformBunny');
  const { data: settings } = await requireSession('/console/settings/bunny', (access) => serverApi<BunnySettings>('/api/platform/settings/bunny', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyBunnyForm initial={settings} />
    </>
  );
}
