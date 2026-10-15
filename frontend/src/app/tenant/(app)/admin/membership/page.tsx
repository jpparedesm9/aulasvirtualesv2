import { getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireCapability, serverApi } from '@/lib/auth/server';
import type { OfferView } from '@/lib/membership/types';
import { tenantRequest } from '@/lib/tenant/request';
import { LazyOfferForm } from './lazy-offer-form';

export default async function MembershipAdminPage() {
  const t = await getTranslations('admin.membership');
  const { data } = await requireCapability('/admin/membership', 'membership:manage', (access) => serverApi<OfferView>('/api/tenant/membership/offer', access));
  const { host } = await tenantRequest();
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <LazyOfferForm initial={data} publicUrl={`https://${host}/unirse`} />
    </>
  );
}
