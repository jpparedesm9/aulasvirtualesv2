import { getTimeZone } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, CourseMaterialDto, MyCourse } from '@/lib/api/types';
import { loadWithPrimary, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { isLockedSection } from '@/lib/material/blocks';
import { firstParam } from '@/lib/material/classroom';
import { courseHref } from '../../course-breadcrumbs';
import { UnitView } from './unit-view';

/** Answer of `GET /api/tenant/designer/availability`: whether the class designer is on for this institution. */
type DesignerAvailability = { enabled: boolean };

type Query = Record<string, string | string[] | undefined>;

/**
 * Function: UnitPage
 *
 * Unit page: its five blocks with the units list beside them. Whoever edits sees the editor view unless `?preview=1` is set
 * («Ver como estudiante»). A unit that does not exist, or the locked marker for whoever views it as a student, is a 404.
 */
export default async function UnitPage({ params, searchParams }: { params: Promise<{ id: string; sectionId: string }>; searchParams: Promise<Query> }) {
  const { id, sectionId } = await params;
  const sp = await searchParams;
  const preview = firstParam(sp.preview) === '1';
  const enc = encodeURIComponent(id);
  // The course record, permissions and my courses load together with /me; without a record (missing or no permission) loadWithPrimary answers 404.
  // `?preview=1` is kept so the preview survives signing in.
  const { access, data: [course, caps, mine, designer] } = await requireSession(`/courses/${id}/units/${sectionId}${preview ? '?preview=1' : ''}`, (token) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, token),
    [
      serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, token),
      serverApi<MyCourse[]>('/api/tenant/me/courses', token),
      // A failing availability read must not take the unit page down: the entry just stays hidden.
      serverApi<DesignerAvailability>('/api/tenant/designer/availability', token).catch((): DesignerAvailability => ({ enabled: false })),
    ],
  ));
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Same rule as the classroom: whoever cannot see content goes back to the course page.
  // Viewing as an editor is a read (`canViewAsEditor` does not drop when the period closes); editing (`canUpdate`) does.
  if (!caps.canViewAsEditor && roles.length === 0) redirect(courseHref(id));
  const view = caps.canViewAsEditor && !preview ? 'editor' : 'student';
  // The material depends on the view (which depends on permissions): a second read, which seeds the client cache.
  const material = await serverApi<CourseMaterialDto>(`/api/tenant/courses/${enc}/material${view === 'student' ? '?view=student' : ''}`, access);
  const section = material.sections.find((s) => s.id === sectionId);
  if (!section || (view === 'student' && isLockedSection(section))) notFound();
  const timezone = await getTimeZone();
  return (
    <UnitView courseId={id} course={course} sectionId={sectionId} view={view} canEdit={caps.canUpdate} viewAsEditor={caps.canViewAsEditor} designerEnabled={designer.enabled} timezone={timezone} initialMaterial={material} />
  );
}
