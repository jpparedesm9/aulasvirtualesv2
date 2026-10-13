import { notFound, redirect } from 'next/navigation';
import type { CategoryDto, CourseAccess, CourseDto, MyCourse, SelfOption } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { classroomRedirect } from '@/lib/material/classroom';
import { CourseView } from './course-view';

export default async function CoursePage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const { id } = await params;
  const sp = await searchParams;
  const { access } = await requireSession(`/courses/${id}`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const [caps, categories, selfOptions, mine] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    serverApi<SelfOption[]>(`/api/tenant/courses/${enc}/self-enrol`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Enlaces antiguos `?item=` (p. ej. de una notificación): el estudiante matriculado va directo al aula.
  const target = classroomRedirect(id, { item: typeof sp.item === 'string' ? sp.item : undefined, t: typeof sp.t === 'string' ? sp.t : undefined }, caps.canUpdate);
  if (target && roles.length > 0) redirect(target);
  return <CourseView course={course} caps={caps} categories={categories} selfOptions={selfOptions} myRoles={roles} />;
}
