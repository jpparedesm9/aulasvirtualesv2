import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { TenantThemeView, ThemeSummary } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { LazyThemeEditor } from './lazy-theme-editor';

export default async function ThemePage() {
  const t = await getTranslations('admin.theme');
  const { access } = await requireCapability('/admin/theme', 'tenant:theme:manage');
  const [catalog, current] = await Promise.all([
    serverApi<ThemeSummary[]>('/api/tenant/themes', access),
    serverApi<TenantThemeView>('/api/tenant/theme', access),
  ]);
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyThemeEditor catalog={catalog} current={current} />
    </>
  );
}
