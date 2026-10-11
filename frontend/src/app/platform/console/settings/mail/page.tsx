import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { MailSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyMailForm } from './lazy-mail-form';

export default async function MailSettingsPage() {
  const t = await getTranslations('platformMail');
  const { data: settings } = await requireSession('/console/settings/mail', (access) => serverApi<MailSettings>('/api/platform/settings/mail', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyMailForm initial={settings} />
    </>
  );
}
