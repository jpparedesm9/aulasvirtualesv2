import { notFound, redirect } from 'next/navigation';
import type { CourseAccess, CourseDto, MyCourse } from '@/lib/api/types';
import { requireSession, serverApi, serverApiOrNull } from '@/lib/auth/server';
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
  const { access } = await requireSession(`/courses/${id}/learn${qs ? `?${qs}` : ''}`);
  const enc = encodeURIComponent(id);
  const course = await serverApiOrNull<CourseDto>(`/api/tenant/courses/${enc}`, access);
  if (!course) notFound();
  const { host } = await tenantRequest();
  // La marca de la cabecera del aula (sin shell): las mismas lecturas en caché que hace el marco del tenant.
  const [caps, mine, tenant, theme] = await Promise.all([
    serverApi<CourseAccess>(`/api/tenant/courses/${enc}/access`, access),
    serverApi<MyCourse[]>('/api/tenant/me/courses', access),
    getTenant(host),
    getTheme(host),
  ]);
  const roles = mine.find((m) => m.course.id === id)?.roles ?? [];
  // Mismo criterio que la pestaña Contenido de la ficha: quien no ve contenido vuelve a la ficha.
  if (!caps.canUpdate && roles.length === 0) redirect(`/courses/${enc}`);
  return <ClassroomView courseId={course.id} courseTitle={course.fullName} brand={tenant ? { name: tenant.name, logoUrl: theme.logoUrl } : undefined} />;
}
