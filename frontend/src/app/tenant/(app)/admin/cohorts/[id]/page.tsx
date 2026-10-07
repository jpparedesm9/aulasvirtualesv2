import { notFound } from 'next/navigation';
import type { CohortDto, CohortMember } from '@/lib/api/types';
import { hasCapability, requireCapability, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { CohortDetail } from './cohort-detail';

export default async function CohortPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { me, access } = await requireCapability(`/admin/cohorts/${id}`, 'cohort:view');
  const cohort = await serverApiOrNull<CohortDto>(`/api/tenant/cohorts/${encodeURIComponent(id)}`, access);
  if (!cohort) notFound();
  const members = await serverApi<CohortMember[]>(`/api/tenant/cohorts/${encodeURIComponent(id)}/members`, access);
  return <CohortDetail initial={cohort} initialMembers={members} canManage={hasCapability(me, 'cohort:manage')} />;
}
