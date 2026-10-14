import type { PageResponse, UserAccount } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { UsersTable } from './users-table';

export default async function UsersPage({ searchParams }: { searchParams: Promise<{ page?: string }> }) {
  const raw = Number((await searchParams).page);
  const page = Number.isInteger(raw) && raw > 0 ? raw : 0;
  const { me, data } = await requireCapability(`/admin/users${page ? `?page=${page}` : ''}`, 'users:view', (access) => serverApi<PageResponse<UserAccount>>(`/api/tenant/users?page=${page}&size=50`, access));
  return <UsersTable key={page} initial={data} page={page} canManage={hasCapability(me, 'users:manage')} canManageRoles={hasCapability(me, 'roles:manage')} entitlement={me.entitlement} canManageBilling={hasCapability(me, 'billing:manage')} />;
}
