import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, CourseMaterialDto } from '@/lib/api/types';
import { loadWithPrimary, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { validateForPlan } from '@/lib/designer/brief-form';
import type { DesignDraft } from '@/lib/designer/types';
import { firstParam } from '@/lib/material/classroom';
import { DesignerView } from './designer-view';

/** Answer of `GET /api/tenant/designer/availability`: whether the class designer is on for this institution. */
type DesignerAvailability = { enabled: boolean };

type Query = Record<string, string | string[] | undefined>;

/**
 * Function: DesignPage
 *
 * Class designer page of a unit. Access rules, in this order: designer off for the institution is a 404 (the draft is not
 * read); a unit missing from the editor material is a 404; without permission to update the course it goes back to the
 * unit; only then is the draft read. `?step=plan` opens the "Plan" step only when the draft is saved and valid for a
 * plan; otherwise (typed by hand) the "Describe" step opens.
 */
export default async function DesignPage({ params, searchParams }: { params: Promise<{ id: string; sectionId: string }>; searchParams: Promise<Query> }) {
  const { id, sectionId } = await params;
  const sp = await searchParams;
  const enc = encodeURIComponent;
  const { access, data: [course, caps, designer, material] } = await requireSession(`/courses/${id}/units/${sectionId}/design`, (token) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc(id)}`, token),
    [
      serverApi<CourseAccess>(`/api/tenant/courses/${enc(id)}/access`, token),
      // A failing availability read is treated as «off»: the page does not exist for this institution.
      serverApi<DesignerAvailability>('/api/tenant/designer/availability', token).catch((): DesignerAvailability => ({ enabled: false })),
      serverApi<CourseMaterialDto>(`/api/tenant/courses/${enc(id)}/material`, token),
    ],
  ));
  if (!designer.enabled) notFound();
  const section = material.sections.find((s) => s.id === sectionId);
  if (!section) notFound();
  if (!caps.canUpdate) redirect(`/courses/${enc(id)}/units/${enc(sectionId)}`);
  const draft = await serverApi<DesignDraft>(`/api/tenant/sections/${enc(sectionId)}/design`, access);
  const planReady = firstParam(sp.step) === 'plan' && draft.saved && Object.keys(validateForPlan(draft.brief)).length === 0;
  return (
    <DesignerView courseId={id} course={course} unit={{ id: section.id, title: section.title, position: section.position }} draft={draft} step={planReady ? 'plan' : 'describe'} />
  );
}
