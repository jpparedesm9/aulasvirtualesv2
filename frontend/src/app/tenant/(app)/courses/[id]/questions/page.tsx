import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import { CourseBreadcrumbs } from '../course-breadcrumbs';
import { LazyBankView } from './lazy';

/**
 * «Banco de preguntas» del curso (`course:update`, spec frente E entrega 2 §10). Verlo es una lectura: sigue al permiso real
 * (`canViewAsEditor`), así que con el periodo cerrado se consulta sin poder escribir (`canUpdate` baja con el periodo).
 */
export default async function QuestionBankPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = await params;
  const { access } = await requireSession(`/courses/${id}/questions`);
  const enc = encodeURIComponent(id);
  const [caps, course] = await Promise.all([
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
  ]);
  if (!course || !caps) notFound();
  if (!(caps.canViewAsEditor || caps.canUpdate)) redirect('/forbidden');
  return (
    <div className="mx-auto w-full max-w-7xl px-5 py-8">
      <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'quiz.bank.title' }]} />
      <LazyBankView courseId={id} canManage={caps.canUpdate && !course.readOnly} readOnly={course.readOnly} />
    </div>
  );
}
