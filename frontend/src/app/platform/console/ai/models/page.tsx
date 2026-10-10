import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Link } from '@/components/ui';
import type { AiModel } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { AiModelsTable } from './ai-models-table';

export default async function AiModelsPage() {
  const t = await getTranslations('platformAi');
  const { data: models } = await requireSession('/console/ai/models', (access) => serverApi<AiModel[]>('/api/platform/ai/models', access));
  return (
    <>
      <PageHeader title={t('modelsTitle')} description={t('modelsDescription')} actions={<Link href="/console/settings/ai">{t('providersLink')}</Link>} />
      <AiModelsTable initial={models} />
    </>
  );
}
