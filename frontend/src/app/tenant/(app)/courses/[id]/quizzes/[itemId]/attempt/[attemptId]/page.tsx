import { notFound } from 'next/navigation';
import { requireSession } from '@/lib/auth/server';
import { learnHref } from '@/lib/material/classroom';
import { CourseBreadcrumbs, loadCourse } from '../../../../course-breadcrumbs';
import { LazyAttemptView } from './lazy';

/**
 * El intento de un cuestionario y su revisión (spec frente E entrega 2 §10): ruta propia para no pesar en el aula. Quién puede verlo lo
 * decide el servidor al leer el intento (solo su dueño; la vista previa, el personal); aquí basta con que el curso exista.
 */
export default async function QuizAttemptPage({ params }: { params: Promise<{ id: string; itemId: string; attemptId: string }> }) {
  const { id, itemId, attemptId } = await params;
  const { access } = await requireSession(`/courses/${id}/quizzes/${itemId}/attempt/${attemptId}`);
  const course = await loadCourse(id, access);
  if (!course) notFound();
  return (
    <div className="mx-auto w-full max-w-5xl px-5 py-8">
      <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'courses.crumbClassroom', href: learnHref(id, { item: itemId }) }, { msg: 'quiz.attempt.crumb' }]} />
      <LazyAttemptView courseId={id} itemId={itemId} attemptId={attemptId} />
    </div>
  );
}
