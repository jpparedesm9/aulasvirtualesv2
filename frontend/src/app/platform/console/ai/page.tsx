import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { Link } from '@/components/ui';
import type { AiAssignment, AiModel, AiSettings, AiUsage } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { AiUsageCard } from './ai-usage-card';
import { LazyAiAssignmentsForm } from './lazy-ai-assignments-form';

export default async function AiPage() {
  const t = await getTranslations('platformAi');
  const { data } = await requireSession('/console/ai', async (access) => {
    const [assignments, models, settings, usage] = await Promise.all([
      serverApi<AiAssignment[]>('/api/platform/ai/assignments', access), serverApi<AiModel[]>('/api/platform/ai/models', access),
      serverApi<AiSettings>('/api/platform/settings/ai', access), serverApi<AiUsage>('/api/platform/ai/usage?days=30', access),
    ]);
    return { assignments, models, settings, usage };
  });
  return (
    <>
      <PageHeader title={t('title')} description={t('description')}
        actions={<div className="flex gap-4"><Link href="/console/ai/models">{t('modelsLink')}</Link><Link href="/console/settings/ai">{t('providersLink')}</Link></div>} />
      <div className="grid gap-9">
        <LazyAiAssignmentsForm assignments={data.assignments} models={data.models} settings={data.settings} />
        <AiUsageCard usage={data.usage} />
      </div>
    </>
  );
}
