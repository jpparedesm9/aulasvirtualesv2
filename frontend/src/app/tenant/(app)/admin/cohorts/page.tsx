import type { CohortDto } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi } from '@/lib/auth/server';
import { CohortsView } from './cohorts-view';

export default async function CohortsPage() {
  const { me, data: cohorts } = await requireCapability('/admin/cohorts', 'cohort:view', (access) => serverApi<CohortDto[]>('/api/tenant/cohorts', access));
  return <CohortsView initial={cohorts} canManage={hasCapability(me, 'cohort:manage')} />;
}
