import { notFound } from 'next/navigation';
import type { SpaceInfo } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { communityBase } from '@/lib/community/constants';
import { CourseBreadcrumbs, loadCourse } from '../../course-breadcrumbs';
import { LazyTopic } from './lazy';

export default async function TopicPage({ params }: { params: Promise<{ id: string; topicId: string }> }) {
  const { id, topicId } = await params;
  const { access } = await requireSession(`/courses/${id}/community/${topicId}`);
  // El espacio trae el estado (solo lectura) y los permisos; 404 si no puede ver la comunidad de este curso.
  const [space, course] = await Promise.all([
    serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access), loadCourse(id, access),
  ]);
  if (!space) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'courses.tabCommunity', href: communityBase(id) }]} /><LazyTopic courseId={id} topicId={topicId} initialSpace={space} /></div>;
}
