import { notFound } from 'next/navigation';
import type { ActivityDto } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { activityHref, CourseBreadcrumbs, loadCourse } from '../../../../course-breadcrumbs';
import { LazyParticipation } from './lazy';

export default async function ParticipationPage({ params }: { params: Promise<{ id: string; itemId: string }> }) {
  const { id, itemId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/activities/${itemId}/participation`);
  // La actividad da el espacio y el título; 404 si no existe o el estudiante no la ve. El permiso del informe lo decide el servidor al pedirlo
  // (un estudiante recibe 403 y la vista muestra el estado «sin permiso»).
  const [activity, course] = await Promise.all([
    serverApiOrNull<ActivityDto>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/activities/by-item/${encodeURIComponent(itemId)}`, access),
    loadCourse(id, access),
  ]);
  if (!activity) notFound();
  return <div className="mx-auto w-full max-w-5xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={[{ label: activity.title, href: activityHref(id, itemId) }, { msg: 'community.participation.title' }]} /><LazyParticipation courseId={id} activity={activity} /></div>;
}
