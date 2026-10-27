import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { VideoServiceSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyVideoServiceForm } from './lazy-video-service-form';

export default async function VideoServiceSettingsPage() {
  const t = await getTranslations('platformVideoService');
  const { data: settings } = await requireSession('/console/settings/video-service', (access) => serverApi<VideoServiceSettings>('/api/platform/settings/video-service', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyVideoServiceForm initial={settings} />
    </>
  );
}
