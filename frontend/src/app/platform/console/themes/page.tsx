import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { ThemeSummary } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { ThemesTable } from './themes-table';

export default async function ThemesPage() {
  const t = await getTranslations('platform');
  const { data: themes } = await requireSession('/console/themes', (access) => serverApi<ThemeSummary[]>('/api/platform/themes', access));
  return (
    <>
      <PageHeader title={t('themes')} />
      <ThemesTable initial={themes} />
    </>
  );
}
