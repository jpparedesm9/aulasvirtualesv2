import { redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, MyCourse } from '@/lib/api/types';
import { loadWithPrimary, requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
import { firstParam } from '@/lib/material/classroom';
import { tenantRequest } from '@/lib/tenant/request';
import { getTenant, getTheme } from '@/lib/tenant/server';
import { ClassroomView } from '../content/classroom-view';

type Query = Record<string, string | string[] | undefined>;

export default async function LearnPage({ params, searchParams }: { params: Promise<{ id: string }>; searchParams: Promise<Query> }) {
  const { id } = await params;
  const sp = await searchParams;
  // Conserva ?item=&t=&preview= para que el enlace profundo sobreviva al inicio de sesión.
  const q = new URLSearchParams();
  for (const k of ['item', 't', 'preview'] as const) { const v = firstParam(sp[k]); if (v) q.set(k, v); }
  const qs = q.toString();
  const enc = encodeURIComponent(id);
  const { host } = await tenantRequest();
  // Ficha, permisos, mis cursos y la marca de la cabecera del aula (las mismas lecturas en caché que hace el marco) salen a la vez que /me
  // (antes: /me → ficha → el resto). Sin ficha (no existe o sin permiso) loadWithPrimary responde 404.
  const { data: [course, caps, mine, tenant, theme] } = await requireSession(`/courses/${id}/learn${qs ? `?${qs}` : ''}`, (access) => loadWithPrimary(
    serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access),
    [
      serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
      serverApi<MyCourse[]>('/api/tenant/me/courses', access),
      getTenant(host),
      getTheme(host),
    ],
  ));
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que la pestaña Contenido de la ficha: quien no ve contenido vuelve a la ficha.
  if (!caps.canViewAsEditor && roles.length === 0) redirect(`/courses/${enc}`);
  return <ClassroomView courseId={course.id} courseTitle={course.fullName} brand={tenant ? { name: tenant.name, logoUrl: theme.logoUrl } : undefined} />;
}
