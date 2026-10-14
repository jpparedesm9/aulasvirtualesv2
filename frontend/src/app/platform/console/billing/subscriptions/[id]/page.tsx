import { notFound } from 'next/navigation';
import type { BillingPlanView, TenantBillingDetail } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { LazyTenantBillingView } from './lazy-tenant-billing-view';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default async function TenantBillingPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  if (!UUID.test(id)) notFound();
  const { data: [detail, plans] } = await requireSession(`/console/billing/subscriptions/${id}`, (access) => Promise.all([
    serverApiOrNull<TenantBillingDetail>(`/api/platform/billing/tenants/${id}`, access),
    serverApi<BillingPlanView[]>('/api/platform/billing/plans', access),
  ]));
  if (!detail) notFound();
  return <LazyTenantBillingView tenantId={id} initial={detail} plans={plans} />;
}
