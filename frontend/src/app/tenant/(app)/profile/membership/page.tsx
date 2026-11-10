import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import type { MyMembership } from '@/lib/membership/types';
import { MyMembershipView } from './my-membership';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * `?sub={id}`: vuelta de PayPal tras «Mantener mi suscripción» (se concilia la sucesora). `?cancelado=1`: la persona se arrepintió en PayPal, no hay nada que hacer
 * y se muestra la página normal.
 */
export default async function MyMembershipPage({ searchParams }: { searchParams: Promise<{ sub?: string | string[] }> }) {
  const { sub } = await searchParams;
  const returnSubscriptionId = typeof sub === 'string' && UUID.test(sub) ? sub : null;
  const t = await getTranslations('membership.me');
  const locale = await getLocale();
  const { data } = await requireSession('/profile/membership', (access) => serverApi<MyMembership>('/api/tenant/membership/me', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MyMembershipView initial={data} locale={locale} returnSubscriptionId={returnSubscriptionId} />
    </>
  );
}
