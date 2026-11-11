import { notFound } from 'next/navigation';
import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { CourseBreadcrumbs } from '../course-breadcrumbs';
import { LazyGroupsView } from './lazy';

export default async function GroupsPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/groups`);
  const enc = encodeURIComponent(id);
  const [caps, course] = await Promise.all([
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
  ]);
  // Quien no puede ver las matrículas no tiene esta pantalla (no se le confirma que existe). Qué puede hacer en ella lo dice `useGroupAccess` en el cliente.
  if (!caps?.canViewEnrolments || !course) notFound();
  return (
    <div className="mx-auto w-full max-w-5xl px-5 py-8">
      <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'groups.title' }]} />
      <LazyGroupsView courseId={id} course={course} />
    </div>
  );
}
