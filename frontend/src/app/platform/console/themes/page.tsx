import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { ThemeSummary } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { ThemesTable } from './themes-table';

export default async function ThemesPage() {
  const t = await getTranslations('platform');
  const { access } = await requireSession('/console/themes');
  const themes = await serverApi<ThemeSummary[]>('/api/platform/themes', access);
  return (
    <>
      <PageHeader title={t('themes')} />
      <ThemesTable initial={themes} />
    </>
  );
}
