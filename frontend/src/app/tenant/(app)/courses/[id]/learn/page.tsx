import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, MyCourse } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { ClassroomView } from '../content/classroom-view';

export default async function LearnPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/learn`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const [caps, mine] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que la pestaña Contenido de la ficha: quien no ve contenido vuelve a la ficha.
  if (!caps.canUpdate && roles.length === 0) redirect(`/courses/${enc}`);
  return <ClassroomView courseId={course.id} courseTitle={course.fullName} />;
}
