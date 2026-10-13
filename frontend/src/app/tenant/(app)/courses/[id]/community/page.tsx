import { notFound } from 'next/navigation';
import type { SpaceInfo } from '@/lib/community/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { CourseBreadcrumbs, loadCourse } from '../course-breadcrumbs';
import { LazyWall } from './lazy';

export default async function CommunityPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/community`);
  // El espacio trae el estado (solo lectura) y los permisos del usuario; 404 si no puede ver la comunidad de este curso.
  const [space, course] = await Promise.all([
    serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access), loadCourse(id, access),
  ]);
  if (!space) notFound();
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'courses.tabCommunity' }]} /><LazyWall courseId={id} initialSpace={space} /></div>;
}
