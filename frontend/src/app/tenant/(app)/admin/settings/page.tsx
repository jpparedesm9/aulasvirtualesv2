import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { TenantInfo } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { LazySettingsForm } from './lazy-settings-form';

export default async function SettingsPage() {
  const { data: tenant } = await requireCapability('/admin/settings', 'tenant:settings:manage', (access) => serverApi<TenantInfo>('/api/tenant/settings', access));
  const t = await getTranslations('admin.settings');
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazySettingsForm initial={{ name: tenant.name, defaultLocale: tenant.defaultLocale, supportedLocales: tenant.supportedLocales, settings: tenant.settings ?? {} }} />
    </>
  );
}
