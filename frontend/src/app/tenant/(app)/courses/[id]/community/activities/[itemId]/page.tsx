import { notFound } from 'next/navigation';
import type { CourseAccess } from '@/lib/api/types';
import type { ActivityDto } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { activityTrail, CourseBreadcrumbs, loadCourse } from '../../../course-breadcrumbs';
import { LazyActivity } from './lazy';

export default async function ActivityPage({ params }: { params: Promise<{ id: string; itemId: string }> }) {
  const { id, itemId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/activities/${itemId}`);
  // El servidor resuelve el ítem a su actividad (con espacio, estado y permisos); 404 si no existe o un estudiante no lo ve (sin publicar).
  const [activity, caps, course] = await Promise.all([
    serverApiOrNull<ActivityDto>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/activities/by-item/${encodeURIComponent(itemId)}`, access),
    // Editar la actividad exige `course:update` (como el material), que no es lo mismo que moderar el foro: lo da el acceso del curso.
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${encodeURIComponent(id)}/access`, access),
    loadCourse(id, access),
  ]);
  if (!activity) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={activityTrail(id, itemId, caps?.canUpdate === true, { label: activity.title })} /><LazyActivity courseId={id} itemId={itemId} initialActivity={activity} canEdit={caps?.canUpdate === true} viewAsEditor={caps?.canViewAsEditor === true} /></div>;
}
