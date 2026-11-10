import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { AccessibilitySettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyAccessibilityForm } from './lazy-accessibility-form';

export default async function AccessibilitySettingsPage() {
  const t = await getTranslations('platform');
  const { data: settings } = await requireSession('/console/settings/accessibility', (access) => serverApi<AccessibilitySettings>('/api/platform/settings/accessibility', access));
  return (
    <>
      <PageHeader title={t('accessibilityTitle')} description={t('accessibilityDescription')} />
      <LazyAccessibilityForm initial={settings} />
    </>
  );
}
