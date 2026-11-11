import type { PageResponse, UserAccount } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { UsersTable } from './users-table';

export default async function UsersPage({ searchParams }: { searchParams: Promise<{ page?: string; neverLoggedIn?: string }> }) {
  const params = await searchParams;
  const raw = Number(params.page);
  const page = Number.isInteger(raw) && raw > 0 ? raw : 0;
  const neverLoggedIn = params.neverLoggedIn === 'true';
  const back = [page ? `page=${page}` : '', neverLoggedIn ? 'neverLoggedIn=true' : ''].filter(Boolean).join('&');
  const { me, data } = await requireCapability(`/admin/users${back ? `?${back}` : ''}`, 'users:view', (access) => serverApi<PageResponse<UserAccount>>(`/api/tenant/users?page=${page}&size=50${neverLoggedIn ? '&neverLoggedIn=true' : ''}`, access));
  // `key`: al cambiar de página o de filtro la tabla se monta de nuevo y la selección de casillas se limpia.
  return <UsersTable key={`${page}-${neverLoggedIn}`} neverLoggedIn={neverLoggedIn} initial={data} page={page} canManage={hasCapability(me, 'users:manage')} canManageRoles={hasCapability(me, 'roles:manage')} entitlement={me.entitlement} canManageBilling={hasCapability(me, 'billing:manage')} />;
}
