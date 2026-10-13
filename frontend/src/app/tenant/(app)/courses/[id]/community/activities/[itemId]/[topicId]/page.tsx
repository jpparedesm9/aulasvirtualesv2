import { notFound } from 'next/navigation';
import type { CourseAccess } from '@/lib/api/types';
import type { ActivityDto } from '@/lib/community/types';
import { activityHref, activityTrail, CourseBreadcrumbs, loadCourse } from '../../../../course-breadcrumbs';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { LazyActivityTopic } from './lazy';

export default async function ActivityTopicPage({ params }: { params: Promise<{ id: string; itemId: string; topicId: string }> }) {
  const { id, itemId, topicId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/activities/${itemId}/${topicId}`);
  // La actividad da el espacio del tema y sus permisos; 404 si no existe o el estudiante no la ve.
  const [activity, caps, course] = await Promise.all([
    serverApiOrNull<ActivityDto>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/activities/by-item/${encodeURIComponent(itemId)}`, access),
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${encodeURIComponent(id)}/access`, access),
    loadCourse(id, access),
  ]);
  if (!activity) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={activityTrail(id, itemId, caps?.canUpdate === true, { label: activity.title, href: activityHref(id, itemId) })} /><LazyActivityTopic courseId={id} itemId={itemId} topicId={topicId} initialActivity={activity} /></div>;
}
