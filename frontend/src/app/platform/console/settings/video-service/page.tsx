import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { DocumentsSettings, VideoServiceSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { DocumentsSection } from './documents-section';
import { LazyVideoServiceForm } from './lazy-video-service-form';

export default async function VideoServiceSettingsPage() {
  const t = await getTranslations('platformVideoService');
  const { data } = await requireSession('/console/settings/video-service', (access) => Promise.all([
    serverApi<VideoServiceSettings>('/api/platform/settings/video-service', access),
    serverApi<DocumentsSettings>('/api/platform/settings/video-service/documents', access),
  ]));
  const [settings, documents] = data;
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <div className="grid gap-9">
        <LazyVideoServiceForm initial={settings} />
        <div className="max-w-2xl"><DocumentsSection initial={documents} /></div>
      </div>
    </>
  );
}
