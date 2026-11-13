import { getTimeZone } from 'next-intl/server';
import { redirect } from 'next/navigation';
import type { CategoryDto, CourseAccess, CourseDto, CourseRole, MyCourse, SelfOption } from '@/lib/api/types';
import type { SpaceInfo } from '@/lib/community/types';
import { loadWithPrimary, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { classroomRedirect, firstParam } from '@/lib/material/classroom';
import { CourseView } from './course-view';

export default async function CoursePage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Record<string, string | string[] | undefined>> }) {
  const { id } = await params;
  const sp = await searchParams;
  const enc = encodeURIComponent(id);
  // Las siete lecturas salen a la vez que /me (antes: /me → ficha → las otras cinco, tres viajes en serie al backend). Si la ficha no existe
  // o no se puede ver, loadWithPrimary responde 404 e ignora los fallos en cascada de las demás.
  // El espacio del muro (`null` si no puede ver la comunidad: sin pestaña) viaja con la ficha para que la pestaña Comunidad abra sin esperar.
  const { data: [course, caps, categories, selfOptions, mine, space, courseRoles] } = await requireSession(`/courses/${id}`, (access) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
    [
      serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
      serverApi<CategoryDto[]>('/api/tenant/categories', access),
      serverApi<SelfOption[]>(`/api/tenant/courses/${enc}/self-enrol`, access),
      serverApi<MyCourse[]>('/api/tenant/me/courses', access),
      serverApiOrNull<SpaceInfo>(`/api/tenant/courses/${enc}/forum/space`, access),
      serverApi<CourseRole[]>('/api/tenant/course-roles', access),
    ],
  ));
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // «Mis notas» en la cabecera: algún rol del curso es de arquetipo estudiante (los códigos de rol los define cada institución).
  const studentCodes = new Set(courseRoles.filter((r) => r.archetype === 'STUDENT').map((r) => r.code));
  const isStudent = roles.some((r) => studentCodes.has(r));
  // Enlaces antiguos `?item=` (p. ej. de una notificación): el estudiante matriculado va directo al aula.
  const target = classroomRedirect(id, { item: firstParam(sp.item), t: firstParam(sp.t) }, caps.canUpdate);
  if (target && roles.length > 0) redirect(target);
  // La zona de next-intl (src/i18n/request.ts), ya validada: una vacía o desconocida en el perfil haría fallar a Intl (RangeError).
  const timezone = await getTimeZone();
  return <CourseView course={course} caps={caps} categories={categories} selfOptions={selfOptions} myRoles={roles} isStudent={isStudent} space={space} timezone={timezone} />;
}
