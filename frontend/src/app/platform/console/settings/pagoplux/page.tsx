import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { PagoPluxSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyPagoPluxForm } from './lazy-pagoplux-form';

export default async function PagoPluxSettingsPage() {
  const t = await getTranslations('platformPagoPlux');
  const { data: settings } = await requireSession('/console/settings/pagoplux', (access) => serverApi<PagoPluxSettings>('/api/platform/settings/pagoplux', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyPagoPluxForm initial={settings} />
    </>
  );
}
