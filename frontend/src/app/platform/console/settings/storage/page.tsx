import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { StorageSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyStorageForm } from './lazy-storage-form';

export default async function StorageSettingsPage() {
  const t = await getTranslations('platformStorage');
  const { access } = await requireSession('/console/settings/storage');
  const [settings, origins] = await Promise.all([
    serverApi<StorageSettings>('/api/platform/settings/storage', access),
    serverApi<{ storageOrigins: string }>('/api/platform/settings/storage/origins', access),
  ]);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyStorageForm initial={settings} origins={origins.storageOrigins} />
    </>
  );
}
