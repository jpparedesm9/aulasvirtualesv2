import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { BillingOverview } from '@/lib/billing/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { LazyBillingView } from './lazy-billing-view';

/** PayPal vuelve aquí con `?paypal=return` (más sus propios parámetros) o `?paypal=cancel`; la vista decide qué hacer con la suscripción PENDING del resumen. */
export default async function BillingPage({ searchParams }: { searchParams: Promise<{ paypal?: string | string[]; pack?: string | string[]; order?: string | string[] }> }) {
  const sp = await searchParams;
  const first = (v: string | string[] | undefined) => (Array.isArray(v) ? v[0] : v);
  const flag = first(sp.paypal);
  const pack = first(sp.pack);
  const order = first(sp.order) ?? '';
  // Retorno de un paquete (ADR-0101): `?pack=return&order=<uuid>` captura y acredita; `?pack=cancel` solo avisa.
  const packReturn = pack === 'return' && /^[0-9a-f-]{36}$/i.test(order) ? { kind: 'return' as const, orderId: order } : pack === 'cancel' ? { kind: 'cancel' as const } : null;
  const { data } = await requireCapability('/admin/billing', 'billing:manage', (access) => serverApi<BillingOverview>('/api/tenant/billing', access));
  const t = await getTranslations('admin.billing');
  const locale = await getLocale();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyBillingView initial={data} locale={locale} paypalReturn={flag === 'return' ? 'return' : flag === 'cancel' ? 'cancel' : null} packReturn={packReturn} />
    </>
  );
}
