import { getTranslations } from 'next-intl/server';
import { notFound } from 'next/navigation';
import { PageHeader } from '@/components/app/page-header';
import { Breadcrumbs } from '@/components/ui/breadcrumbs';
import type { RoleView, UserWithRoles } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { LazyUserDetail } from './lazy-user-detail';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

export default async function UserDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  if (!UUID.test(id)) notFound();
  const { me, data: [detail, roles] } = await requireCapability(`/admin/users/${id}`, 'users:view', (access) => Promise.all([
    serverApi<UserWithRoles>(`/api/tenant/users/${id}`, access),
    serverApi<RoleView[]>('/api/tenant/roles', access),
  ]));
  const t = await getTranslations('admin.users');
  const tc = await getTranslations('common');
  return (
    <>
      <PageHeader title={detail.user.displayName} description={t('detail')}
        breadcrumbs={<Breadcrumbs ariaLabel={tc('breadcrumbs')} items={[{ label: t('title'), href: '/admin/users' }, { label: detail.user.displayName }]} />} />
      <LazyUserDetail initial={detail} roles={roles} canManage={hasCapability(me, 'users:manage')} canManageRoles={hasCapability(me, 'roles:manage')} canManageMembership={hasCapability(me, 'membership:manage')} />
    </>
  );
}
