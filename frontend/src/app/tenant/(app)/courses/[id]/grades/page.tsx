import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto } from '@/lib/api/types';
import { requireSession, serverApiOrNull } from '@/lib/auth/server';
import type { MyGrades } from '@/lib/gradebook/types';
import { CourseBreadcrumbs } from '../course-breadcrumbs';
import { LazyGradebookView, LazyMyGradesView, LazyStructurePanel } from './lazy';

/**
 * «Calificaciones» del curso. La cuadrícula es para quien califica (`assignment:grade`) o ve todas las notas (`grades:viewall`); si además
 * administra el libro (`course:update`) tiene la estructura en otra pestaña. Quien solo administra el curso no puede leer la cuadrícula:
 * ve directamente el editor de la estructura. El resto ve «Mis notas» en esta misma ruta si es estudiante del curso (lo decide el
 * servidor: 403 si no lo es, y entonces la pantalla de acceso denegado); su primera lectura viaja con la página.
 *
 * Ver la estructura es una lectura: sigue al permiso real (`canViewAsEditor`), no a `canUpdate`, que baja con el periodo cerrado; así quien
 * solo administra el curso la sigue viendo (de solo lectura) en un periodo cerrado en vez de caer en el acceso denegado.
 */
export default async function GradesPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<{ tab?: string | string[] }> }) {
  const { id } = await params;
  const { tab } = await searchParams;
  const enc = encodeURIComponent(id);
  const { access, data: [caps, course] } = await requireSession(`/courses/${id}/grades`, (token) => Promise.all([
    serverApiOrNull<CourseAccess>(`/api/tenant/courses/${enc}/access`, token),
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, token),
  ]));
  if (!course || !caps) notFound();
  const editor = caps.canViewAsEditor || caps.canUpdate;
  if (!(caps.canGrade || caps.canViewAllGrades || editor)) {
    // Esta lectura sí depende de la anterior: solo se pide «Mis notas» a quien no califica ni administra el libro.
    const mine = await serverApiOrNull<MyGrades>(`/api/tenant/courses/${enc}/gradebook/me`, access);
    if (!mine) redirect('/forbidden');
    return (
      <div className="mx-auto w-full max-w-5xl px-5 py-8">
        <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'gradebook.mine.title' }]} />
        <LazyMyGradesView courseId={id} initial={mine} />
      </div>
    );
  }
  return (
    <div className="mx-auto w-full max-w-7xl px-5 py-8">
      <CourseBreadcrumbs courseId={id} course={course} trail={[{ msg: 'gradebook.title' }]} />
      {caps.canGrade || caps.canViewAllGrades
        ? <LazyGradebookView courseId={id} course={course} canGrade={caps.canGrade} canViewAll={caps.canViewAllGrades} canUpdate={editor}
          initialTab={tab === 'structure' && editor ? 'structure' : 'grid'} />
        : <LazyStructurePanel courseId={id} course={course} canManage={caps.canUpdate && !course.readOnly} standalone />}
    </div>
  );
}
