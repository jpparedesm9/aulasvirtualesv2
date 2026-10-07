import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { PageResponse, TenantInfo } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { TenantsTable } from './tenants-table';

export default async function TenantsPage({ searchParams }: { searchParams: Promise<{ page?: string }> }) {
  const t = await getTranslations('platform');
  const raw = Number((await searchParams).page);
  const page = Number.isInteger(raw) && raw > 0 ? raw : 0;
  const { access } = await requireSession(`/console/tenants${page ? `?page=${page}` : ''}`);
  const data = await serverApi<PageResponse<TenantInfo>>(`/api/platform/tenants?page=${page}&size=50`, access);
  return (
    <>
      <PageHeader title={t('tenants')} />
      <TenantsTable key={page} initial={data} page={page} />
    </>
  );
}
