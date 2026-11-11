import { requireCapability, serverApi } from '@/lib/auth/server';
import type { PeriodDto } from '@/lib/periods/types';
import { PeriodsView } from './periods-view';

export default async function PeriodsPage() {
  const { data: periods } = await requireCapability('/admin/periods', 'period:manage', (access) => serverApi<PeriodDto[]>('/api/tenant/periods', access));
  return <PeriodsView initial={periods} />;
}
