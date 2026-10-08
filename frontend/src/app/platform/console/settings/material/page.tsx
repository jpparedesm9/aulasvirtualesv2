import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { QuotaDefaultsDto } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { QuotaDefaultsForm } from './quota-defaults-form';

export default async function MaterialQuotaPage() {
  const t = await getTranslations('platformQuota');
  const { access } = await requireSession('/console/settings/material');
  const defaults = await serverApi<QuotaDefaultsDto>('/api/platform/material/quota-defaults', access);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <QuotaDefaultsForm initial={defaults} />
    </>
  );
}
