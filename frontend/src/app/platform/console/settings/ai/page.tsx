import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { AiSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyAiProvidersForm } from './lazy-ai-providers-form';

export default async function AiProvidersPage() {
  const t = await getTranslations('platformAi');
  const { data: settings } = await requireSession('/console/settings/ai', (access) => serverApi<AiSettings>('/api/platform/settings/ai', access));
  return (
    <>
      <PageHeader title={t('providersTitle')} description={t('providersDescription')} />
      <LazyAiProvidersForm initial={settings} />
    </>
  );
}
