import { getLocale, getTranslations } from 'next-intl/server';
import { PageHeader } from '@/components/app/page-header';
import { requireSession, serverApi } from '@/lib/auth/server';
import type { MyMembership } from '@/lib/membership/types';
import { MyMembershipView } from './my-membership';

export default async function MyMembershipPage() {
  const t = await getTranslations('membership.me');
  const locale = await getLocale();
  const { data } = await requireSession('/profile/membership', (access) => serverApi<MyMembership>('/api/tenant/membership/me', access));
  return (
    <>
      <PageHeader title={t('title')} description={t('description')} />
      <MyMembershipView initial={data} locale={locale} />
    </>
  );
}
