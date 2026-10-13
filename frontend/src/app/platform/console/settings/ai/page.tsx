import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Breadcrumbs } from '@/components/ui';
import type { AiSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyAiProvidersForm } from './lazy-ai-providers-form';

export default async function AiProvidersPage() {
  const [t, tn, tc] = await Promise.all([getTranslations('platformAi'), getTranslations('nav'), getTranslations('common')]);
  const { data: settings } = await requireSession('/console/settings/ai', (access) => serverApi<AiSettings>('/api/platform/settings/ai', access));
  return (
    <>
      <PageHeader breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: tn('ai'), href: '/console/ai' }, { label: t('providersTitle') }]} />} title={t('providersTitle')} description={t('providersDescription')} />
      <LazyAiProvidersForm initial={settings} />
    </>
  );
}
