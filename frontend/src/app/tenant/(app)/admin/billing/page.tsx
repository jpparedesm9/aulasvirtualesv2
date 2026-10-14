import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BillingOverview } from '@/lib/billing/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { LazyBillingView } from './lazy-billing-view';

/** PayPal vuelve aquí con `?paypal=return` (más sus propios parámetros) o `?paypal=cancel`; la vista decide qué hacer con la suscripción PENDING del resumen. */
export default async function BillingPage({ searchParams }: { searchParams: Promise<{ paypal?: string | string[] }> }) {
  const sp = await searchParams;
  const flag = Array.isArray(sp.paypal) ? sp.paypal[0] : sp.paypal;
  const t = await getTranslations('admin.billing');
  const locale = await getLocale();
  const { data } = await requireCapability('/admin/billing', 'billing:manage', (access) => serverApi<BillingOverview>('/api/tenant/billing', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyBillingView initial={data} locale={locale} paypalReturn={flag === 'return' ? 'return' : flag === 'cancel' ? 'cancel' : null} />
    </>
  );
}
