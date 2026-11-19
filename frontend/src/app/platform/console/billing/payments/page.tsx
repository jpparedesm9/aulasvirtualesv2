import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import type { TenantSubscriptionRow } from '@/lib/api/types';
import { requireSession, serverApi } from '@/lib/auth/server';
import { dateToIso } from '@/lib/platform-billing/format';
import { PAGE_SIZE, pageOf, qs } from '@/lib/platform-billing/query';
import { PAYMENT_PROVIDERS, PAYMENT_TYPES, type PaymentProvider, type PaymentType, type PaymentsPage } from '@/lib/platform-withdrawals/types';
import { PaymentsView } from './payments-view';

const DATE = /^\d{4}-\d{2}-\d{2}$/;
const EMPTY: PaymentsPage = { rows: [], totals: { platformPlanCents: 0, addonPackCents: 0, membershipCents: 0, refundCents: 0, withdrawalCents: 0, commissionCents: 0, cashFlowCents: 0 } };

export default async function BillingPaymentsPage({ searchParams }: { searchParams: Promise<{ type?: string; provider?: string; from?: string; to?: string; tenant?: string; page?: string }> }) {
  const t = await getTranslations('platformBilling');
  const sp = await searchParams;
  const type: PaymentType | '' = (PAYMENT_TYPES as readonly string[]).includes(sp.type ?? '') ? (sp.type as PaymentType) : '';
  const provider: PaymentProvider | '' = (PAYMENT_PROVIDERS as readonly string[]).includes(sp.provider ?? '') ? (sp.provider as PaymentProvider) : '';
  const from = DATE.test(sp.from ?? '') && dateToIso(sp.from!) ? sp.from! : '';
  const to = DATE.test(sp.to ?? '') && dateToIso(sp.to!) ? sp.to! : '';
  const tenant = (sp.tenant ?? '').trim().toLowerCase().slice(0, 100);
  const page = pageOf(sp.page);
  const next = `/console/billing/payments${qs({ type, provider, from, to, tenant, page: page || undefined })}`;

  const { data } = await requireSession(next, async (access) => {
    // El backend filtra por id de institución: el identificador (slug) se resuelve con el buscador de suscripciones y se exige coincidencia exacta.
    let tenantId = '';
    if (tenant) {
      const rows = await serverApi<TenantSubscriptionRow[]>(`/api/platform/billing/subscriptions${qs({ query: tenant, size: 50 })}`, access);
      tenantId = rows.find((r) => r.tenant.slug === tenant)?.tenant.tenantId ?? '';
      // Sin coincidencia no se pide nada: un filtro ignorado mostraría los pagos de todas las instituciones como si fueran de esta.
      if (!tenantId) return { result: EMPTY, tenantId, tenantUnresolved: true };
    }
    const result = await serverApi<PaymentsPage>(`/api/platform/payments${qs({ type, provider, from: dateToIso(from), to: dateToIso(to, true), tenantId, page, size: PAGE_SIZE })}`, access);
    return { result, tenantId, tenantUnresolved: false };
  });
  return (
    <>
      <PageHeader title={t('paymentsPageTitle')} description={t('paymentsPageDescription')} />
      <PaymentsView initial={data.result} type={type} provider={provider} from={from} to={to} tenant={tenant} tenantId={data.tenantId}
        tenantUnresolved={data.tenantUnresolved} page={page} />
    </>
  );
}
