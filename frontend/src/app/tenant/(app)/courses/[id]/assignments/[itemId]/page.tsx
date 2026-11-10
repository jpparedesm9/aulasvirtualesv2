import { notFound, redirect } from 'next/navigation';
import type { CourseDto } from '@/lib/api/types';
import type { AssignmentDto } from '@/lib/assignment/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { LazySubmissionsPanel } from './lazy';

export default async function AssignmentSubmissionsPage({ params }: { params: Promise<{ id: string; itemId: string }> }) {
  const { id, itemId } = await params;
  const { access } = await requireSession(`/courses/${id}/assignments/${itemId}`);
  const enc = encodeURIComponent;
  const [assignment, course] = await Promise.all([
    serverApiOrNull<AssignmentDto>(`/api/tenant/courses/${enc(id)}/assignments/${enc(itemId)}`, access),
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc(id)}`, access),
  ]);
  // El servidor devuelve 404 si la tarea o el curso no existen o no son visibles para quien pregunta.
  if (!assignment || !course) notFound();
  // Solo quien puede calificar ve entregas: un estudiante (que sí ve la tarea) recibe la pantalla de acceso denegado, como en las páginas de administración.
  if (!assignment.canGrade) redirect('/forbidden');
  return <div className="mx-auto w-full max-w-5xl px-5 py-8"><LazySubmissionsPanel courseId={id} courseTitle={course.fullName} assignment={assignment} /></div>;
}
