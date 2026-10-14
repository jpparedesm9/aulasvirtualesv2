import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { PayPalSettings } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { LazyPayPalForm } from './lazy-paypal-form';

export default async function PayPalSettingsPage() {
  const t = await getTranslations('platformPayPal');
  const { data: settings } = await requireSession('/console/settings/paypal', (access) => serverApi<PayPalSettings>('/api/platform/settings/paypal', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyPayPalForm initial={settings} />
    </>
  );
}
