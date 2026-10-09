import { notFound } from 'next/navigation';
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { SiteHomeAdmin } from '@/lib/site/types';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { LazySiteEditor } from './lazy';

export default async function SiteEditorPage() {
  const t = await getTranslations('admin.site');
  const { data: [initial, tenant] } = await requireCapability('/admin/site', 'tenant:site:manage', (access) => Promise.all([
    serverApi<SiteHomeAdmin>('/api/tenant/site/home', access),
    tenantRequest().then(({ host }) => getTenant(host)),
  ]));
  if (!tenant) notFound();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazySiteEditor initial={initial} defaultLocale={tenant.defaultLocale} locales={tenant.supportedLocales} tenantName={tenant.name} />
    </>
  );
}
