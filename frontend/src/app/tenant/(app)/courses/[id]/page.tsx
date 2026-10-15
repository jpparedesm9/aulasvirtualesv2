import { getTimeZone } from 'next-intl/server';
import { notFound, redirect } from 'next/navigation';
import type { CategoryDto, CourseAccess, CourseDto, MyCourse, SelfOption } from '@/lib/api/types';
import type { SpaceInfo } from '@/lib/community/types';
import { hasCapability, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { classroomRedirect, firstParam } from '@/lib/material/classroom';
import { CourseView } from './course-view';

export default async function CoursePage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const { id } = await params;
  const sp = await searchParams;
  const { me, access } = await requireSession(`/courses/${id}`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  // El espacio del muro (`null` si no puede ver la comunidad: sin pestaña) viaja con la ficha para que la pestaña Comunidad abra sin esperar.
  const [caps, categories, selfOptions, mine, space] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<CategoryDto[]>('/api/tenant/categories', access),
    serverApi<SelfOption[]>(`/api/tenant/courses/${enc}/self-enrol`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
    serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${enc}/forum/space`, access),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Enlaces antiguos `?item=` (p. ej. de una notificación): el estudiante matriculado va directo al aula.
  const target = classroomRedirect(id, { item: firstParam(sp.item), t: firstParam(sp.t) }, caps.canUpdate);
  if (target && roles.length > 0) redirect(target);
  // La zona de next-intl (src/i18n/request.ts), ya validada: una vacía o desconocida en el perfil haría fallar a Intl (RangeError).
  const timezone = await getTimeZone();
  return <CourseView course={course} caps={caps} categories={categories} selfOptions={selfOptions} myRoles={roles} space={space} timezone={timezone} canEditProfile={hasCapability(me, 'users:manage')} />;
}
