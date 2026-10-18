import type { CohortDto, CohortMember } from '@/lib/api/types';
import { hasCapability, loadWithPrimary, requireCapability, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { CohortDetail } from './cohort-detail';

export default async function CohortPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const enc = encodeURIComponent(id);
  // Cohorte y miembros a la vez que /me (antes: /me → cohorte → miembros, tres viajes en serie). Sin cohorte, loadWithPrimary responde 404.
  const { me, data: [cohort, members] } = await requireCapability(`/admin/cohorts/${id}`, 'cohort:view', (access) => loadWithPrimary(
    serverApiOrNull<CohortDto>(`/api/tenant/cohorts/${enc}`, access),
    [serverApi<CohortMember[]>(`/api/tenant/cohorts/${enc}/members`, access)],
  ));
  return <CohortDetail initial={cohort} initialMembers={members} canManage={hasCapability(me, 'cohort:manage')} />;
}
