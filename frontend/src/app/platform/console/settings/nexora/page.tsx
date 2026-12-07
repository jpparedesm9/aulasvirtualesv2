import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { NexoraSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyNexoraForm } from './lazy-nexora-form';

export default async function NexoraSettingsPage() {
  const t = await getTranslations('platformNexora');
  const { data: settings } = await requireSession('/console/settings/nexora', (access) => serverApi<NexoraSettings>('/api/platform/settings/nexora', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyNexoraForm initial={settings} />
    </>
  );
}
