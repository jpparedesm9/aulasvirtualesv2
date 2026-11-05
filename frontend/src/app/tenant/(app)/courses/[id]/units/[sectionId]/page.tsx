import { getTimeZone, getTranslations } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, CourseMaterialDto, MyCourse } from '@/lib/api/types';
import { loadWithPrimary, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { isLockedSection, unitTitle } from '@/lib/material/blocks';
import { firstParam } from '@/lib/material/classroom';
import { CourseBreadcrumbs, courseHref } from '../../course-breadcrumbs';
import { UnitView } from './unit-view';

type Query = Record<string, string | string[] | undefined>;

/**
 * Página de una unidad: sus cinco apartados con la lista de unidades al lado. Quien edita ve la vista de editor salvo con `?preview=1`
 * («Ver como estudiante»). Una unidad que no existe, o el marcador bloqueado para quien la ve como estudiante, es 404.
 */
export default async function UnitPage({ params, searchParams }: { params: Promise<{ id: string; sectionId: string }>; searchParams: Promise<Query> }) {
  const { id, sectionId } = await params;
  const sp = await searchParams;
  const preview = firstParam(sp.preview) === '1';
  const enc = encodeURIComponent(id);
  // Ficha, permisos y mis cursos salen a la vez que /me; sin ficha (no existe o sin permiso) loadWithPrimary responde 404.
  // `?preview=1` se conserva para que la vista previa sobreviva al inicio de sesión.
  const { access, data: [course, caps, mine] } = await requireSession(`/courses/${id}/units/${sectionId}${preview ? '?preview=1' : ''}`, (token) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, token),
    [
      serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, token),
      serverApi<MyCourse[]>('/api/tenant/me/courses', token),
    ],
  ));
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que el aula: quien no ve contenido vuelve a la ficha.
  if (!caps.canUpdate && roles.length === 0) redirect(courseHref(id));
  const view = caps.canUpdate && !preview ? 'editor' : 'student';
  // El material depende de la vista (y esta de los permisos): segunda lectura, que siembra la caché del cliente.
  const material = await serverApi<CourseMaterialDto>(`/api/tenant/courses/${enc}/material${view === 'student' ? '?view=student' : ''}`, access);
  const section = material.sections.find((s) => s.id === sectionId);
  if (!section || (view === 'student' && isLockedSection(section))) notFound();
  const timezone = await getTimeZone();
  const { heading } = unitTitle(section, await getTranslations('units'));
  return (
    <UnitView courseId={id} course={course} sectionId={sectionId} view={view} canEdit={caps.canUpdate} timezone={timezone} initialMaterial={material}
      breadcrumbs={<CourseBreadcrumbs courseId={id} course={course} trail={[{ label: heading }]} />} />
  );
}
