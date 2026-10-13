import { notFound } from 'next/navigation';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { communityBase } from '@/lib/community/constants';
import { CourseBreadcrumbs, loadCourse } from '../../course-breadcrumbs';
import type { SpaceInfo } from '@/lib/community/types';
import { LazyReports } from './lazy';

export default async function CommunityModerationPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/community/moderation`);
  const [space, course] = await Promise.all([
    serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${encodeURIComponent(id)}/forum/space`, access), loadCourse(id, access),
  ]);
  if (!space) notFound();
  // Quien no modera ve el estado «sin permiso» (la vista no pide la cola); el servidor responde 403 igualmente a esa cola.
  return <div className="mx-auto w-full max-w-4xl px-5 py-8"><CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'courses.tabCommunity', href: communityBase(id) }, { msg: 'community.moderation.title' }]} /><LazyReports courseId={id} initialSpace={space} /></div>;
}
