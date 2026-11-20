import { notFound } from 'next/navigation';
import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { MaintenanceView } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant } from '@/lib/tenant/server';
import { MaintenanceForm } from './maintenance-form';

export default async function MaintenancePage() {
  const { me, data: [initial, tenant] } = await requireCapability('/admin/maintenance', 'tenant:maintenance:manage', (access) => Promise.all([
    serverApi<MaintenanceView>('/api/tenant/site/maintenance', access),
    tenantRequest().then(({ host }) => getTenant(host)),
  ]));
  const t = await getTranslations('admin.maintenance');
  if (!tenant) notFound();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MaintenanceForm initial={initial} defaultLocale={tenant.defaultLocale} locales={tenant.supportedLocales} canBypass={hasCapability(me, 'tenant:maintenance:bypass')} />
    </>
  );
}
