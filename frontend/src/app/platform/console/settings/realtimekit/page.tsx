import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { RealtimeKitSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyRealtimeKitForm } from './lazy-realtimekit-form';

export default async function RealtimeKitSettingsPage() {
  const t = await getTranslations('platformRealtimeKit');
  const { data: settings } = await requireSession('/console/settings/realtimekit', (access) => serverApi<RealtimeKitSettings>('/api/platform/settings/realtimekit', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyRealtimeKitForm initial={settings} />
    </>
  );
}
